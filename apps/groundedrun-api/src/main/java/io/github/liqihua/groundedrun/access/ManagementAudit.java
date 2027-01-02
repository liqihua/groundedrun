package io.github.liqihua.groundedrun.access;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.List;
import java.util.UUID;

@Component
public class ManagementAudit implements HandlerInterceptor {
    private static final String KEY = ManagementAudit.class.getName();
    private record Attempt(UUID requestId, String action) {}
    private final JdbcTemplate db;

    ManagementAudit(JdbcTemplate db) {
        this.db = db;
    }

    // Registered before authentication and JSON binding, so rejected changes also have an ID.
    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
        if (handler instanceof HandlerMethod method) {
            var change = method.getMethodAnnotation(ManagementChange.class);
            if (change != null) {
                var attempt = new Attempt(UUID.randomUUID(), change.value());
                req.setAttribute(KEY, attempt);
                res.setHeader("X-Request-Id", attempt.requestId().toString());
            }
        }
        return true;
    }

    /** Bind only to the current write transaction. A pooled connection cannot inherit the actor. */
    private static final String CONTEXT = """
            SELECT set_config('groundedrun.audit_request',?,true) AS request_id,
                   set_config('groundedrun.audit_actor',?,true) AS actor,
                   set_config('groundedrun.audit_action',?,true) AS action
            """;

    private static Object[] context(UUID resource) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)
                || !(attrs.getRequest().getAttribute(KEY) instanceof Attempt attempt)
                || !(attrs.getRequest().getAttribute("account") instanceof String actor))
            throw new IllegalStateException("Management change requires an audited transaction");
        return resource == null ? new Object[]{attempt.requestId().toString(), actor, attempt.action()}
                : new Object[]{attempt.requestId().toString(), actor, attempt.action(), resource};
    }

    public static void bind(JdbcTemplate db) {
        db.queryForMap(CONTEXT, context(null));
    }

    // A shared tenant fence alone would let two toggles observe the same previous setting.
    public static void bindToolChange(JdbcTemplate db, UUID library) {
        db.queryForMap(CONTEXT + " FROM groundedrun.library WHERE id=? FOR NO KEY UPDATE", context(library));
    }

    // Piggyback on the existing tenant lock instead of adding a round trip to each grant.
    static List<Boolean> lock(JdbcTemplate db, UUID tenant) {
        return db.query(CONTEXT + ", active FROM groundedrun.tenant WHERE id=? FOR UPDATE",
                (rs, i) -> rs.getBoolean("active"), context(tenant));
    }

    @Override
    public void afterCompletion(HttpServletRequest req, HttpServletResponse res, Object handler, Exception ex) {
        if (!(req.getAttribute(KEY) instanceof Attempt attempt)) return;
        int status = res.getStatus();
        if (status < 400 && ex == null) return;
        if (status < 400) status = 500;
        String result = switch (status) {
            case 401, 403, 404 -> "DENIED";
            default -> "FAILED";
        };
        // Controller transactions have finished. Never copy unverified names, payloads or exceptions.
        var actor = (String) req.getAttribute("account");
        var ids = rejectedScope(req);
        try {
            db.update("""
                    WITH addressed AS (
                        SELECT t.id tenant_id,w.id workspace_id,l.id library_id
                        FROM groundedrun.tenant t
                        LEFT JOIN groundedrun.workspace w ON w.tenant_id=t.id
                            AND w.id=coalesce(?::uuid,(SELECT workspace_id FROM groundedrun.library WHERE id=?))
                        LEFT JOIN groundedrun.library l ON l.workspace_id=w.id AND l.id=?
                        WHERE (t.id=? OR (?::uuid IS NULL AND w.id IS NOT NULL))
                          AND (?::uuid IS NULL OR w.id IS NOT NULL) AND (?::uuid IS NULL OR l.id IS NOT NULL)
                          AND EXISTS (SELECT FROM groundedrun.tenant_member m WHERE m.tenant_id=t.id AND m.username=?)
                    )
                    INSERT INTO groundedrun.management_audit
                        (request_id,actor,action,result,error_status,tenant_id,workspace_id,library_id,target_type,target_id)
                    SELECT ?,?,?,?,?,tenant_id,workspace_id,library_id,'attempt',
                           coalesce(library_id,workspace_id,tenant_id)::text
                    FROM (VALUES (1)) stub(n) LEFT JOIN addressed ON true
                    """, ids.workspace(), ids.library(), ids.library(), ids.tenant(), ids.tenant(), ids.workspace(),
                    ids.library(), actor, attempt.requestId(), actor, attempt.action(), result, status);
        } catch (RuntimeException unavailable) {
            LoggerFactory.getLogger(ManagementAudit.class).error("Failed to audit rejected change requestId={} status={}",
                    attempt.requestId(), status);
        }
    }

    private ScopeIds rejectedScope(HttpServletRequest request) {
        try {
            return ScopeIds.read(request);
        } catch (ResponseStatusException malformed) {
            return new ScopeIds(null, null, null);
        }
    }
}
