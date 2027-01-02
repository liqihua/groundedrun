package io.github.liqihua.groundedrun.access;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;
import java.util.function.Supplier;
import static io.github.liqihua.groundedrun.access.LibraryAccess.Role;

/** Persist the exact enqueue-time grant. Never mint a new user scope when resuming a job. */
@Service
public class WorkAccess {
    private final JdbcTemplate db;
    private final LibraryAccess access;
    private final ObjectMapper json;
    private final TransactionTemplate tx;

    public WorkAccess(JdbcTemplate db, LibraryAccess access, ObjectMapper json, TransactionTemplate tx) {
        this.db = db;
        this.access = access;
        this.json = json;
        this.tx = tx;
    }

    public interface Watch extends AutoCloseable {
        @Override void close();
    }

    // A quiet model stream may not deliver another token for minutes. Poll independently of
    // Reactor's event loop. Event and commit checks remain authoritative between polls.
    public Watch watch(LibraryScope scope, Runnable stop) {
        var monitor = Thread.startVirtualThread(() -> {
            try {
                while (true) {
                    Thread.sleep(500);
                    check(scope, Role.READER);
                }
            } catch (InterruptedException completed) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException revoked) {
                if (!Thread.currentThread().isInterrupted()) stop.run();
            }
        });
        return monitor::interrupt;
    }

    public String encode(LibraryScope scope) {
        return json.writeValueAsString(scope);
    }

    public LibraryScope decode(String ticket, UUID library) {
        if (ticket == null) throw new Revoked();
        LibraryScope scope = json.readValue(ticket, LibraryScope.class);
        if (!library.equals(scope.library()) || scope.tenant() == null || scope.workspace() == null
                || scope.epoch() == null || scope.workspaceEpoch() == null
                || (scope.grant() == null) != (scope.username() == null)) throw new Revoked();
        return scope;
    }

    public static final class Revoked extends ResponseStatusException {
        public Revoked() {
            super(org.springframework.http.HttpStatus.NOT_FOUND, "执行权限已变化，请重新发起任务");
        }
    }

    // Actorless scopes are restricted to the resource queues. They cannot authorize personal reads.
    public void check(LibraryScope scope, Role role) {
        if (scope.username() == null) {
            if (!Boolean.TRUE.equals(db.queryForObject("""
                    SELECT EXISTS(SELECT FROM groundedrun.active_library
                      WHERE library_id=? AND service_scope=jsonb_strip_nulls(?::jsonb))
                    """, Boolean.class, scope.library(), encode(scope)))) throw new Revoked();
        } else {
            if (scope.grant() == null) throw new Revoked();
            try {
                access.require(scope, role);
            } catch (ResponseStatusException denied) {
                throw new Revoked();
            }
        }
    }

    // All membership and lifecycle writers take FOR UPDATE on this tenant. Acquire only at
    // publication, then read again in READ COMMITTED. Never hold the lock during model/remote I/O.
    public void fence(LibraryScope scope, Role role) {
        if (!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Publication requires a transaction");
        if (db.queryForList("SELECT id FROM groundedrun.tenant WHERE id=? FOR SHARE",
                UUID.class, scope.tenant()).isEmpty()) throw new Revoked();
        check(scope, role);
    }

    // Register on entry for short synchronous mutations that may return through several paths.
    public void beforeCommit(LibraryScope scope, Role role) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void beforeCommit(boolean readOnly) {
                fence(scope, role);
            }
        });
    }

    public <T> T publish(LibraryScope scope, Role role, Supplier<T> action) {
        return tx.execute(status -> {
            fence(scope, role);
            return action.get();
        });
    }
}
