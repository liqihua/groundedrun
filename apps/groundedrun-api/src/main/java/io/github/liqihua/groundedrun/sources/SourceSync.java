package io.github.liqihua.groundedrun.sources;

import io.github.liqihua.groundedrun.access.WorkAccess;
import io.github.liqihua.groundedrun.access.LibraryAccess;
import io.github.liqihua.groundedrun.access.LibraryScope;

import io.github.liqihua.groundedrun.knowledge.KnowledgeService;
import io.github.liqihua.groundedrun.sources.KnowledgeSourceConnector.Entry;
import io.github.liqihua.groundedrun.sources.SourceManager.Source;
import io.github.liqihua.groundedrun.sources.SourceWorker.Job;

import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Component
class SourceSync {
    private record Existing(
            UUID id,
            String sourceId,
            String name,
            String remoteRevision,
            boolean sourceBlocked,
            boolean withdrawn) {}

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final SourceManager manager;
    private final KnowledgeService knowledge;
    private final WorkAccess work;

    SourceSync(WorkAccess work,
            JdbcTemplate db,
            TransactionTemplate tx,
            SourceManager manager,
            KnowledgeService knowledge) {
        this.work = work;
        this.db = db;
        this.tx = tx;
        this.manager = manager;
        this.knowledge = knowledge;
    }

    LibraryScope check(Job job, boolean publication) {
        var scope = work.decode(job.ticket(), job.libraryId());
        if (!java.util.Objects.equals(job.actor(), scope.username())) throw new WorkAccess.Revoked();
        if (publication) work.fence(scope, LibraryAccess.Role.OWNER);
        else work.check(scope, LibraryAccess.Role.OWNER);
        return scope;
    }

    void execute(Job job, Source source) {
        var connector = manager.connector(source);
        var connection = manager.connection(source);
        var entries = connector.list(connection, () -> heartbeat(job));
        check(job, false);
        var current =
                db
                        .query(
                                """
                                SELECT id,source_id,name,remote_revision,source_blocked,withdrawn_at IS NOT NULL AS withdrawn
                                FROM groundedrun.document WHERE source_ref=?
                                """,
                                DataClassRowMapper.newInstance(Existing.class),
                                source.id())
                        .stream()
                        .collect(Collectors.toMap(Existing::sourceId, d -> d));
        var keys = entries.stream().map(Entry::key).collect(Collectors.toSet());
        var absent =
                current.values().stream().filter(doc -> !keys.contains(doc.sourceId())).toList();
        var renames =
                source.kind().equals("github")
                        ? renames(current, entries, absent)
                        : Map.<String, Existing>of();
        // A failed page must never be interpreted as an upstream deletion.
        var renamed = java.util.Set.copyOf(renames.values());
        var missing =
                absent.stream()
                        .filter(old -> !old.sourceBlocked() && !renamed.contains(old))
                        .map(Existing::id)
                        .toArray(UUID[]::new);
        if (missing.length > 0) {
            tx.executeWithoutResult(
                    status -> {
                        heartbeat(job);
                        check(job, true);
                        int count =
                                db.update(
                                        "UPDATE groundedrun.document SET source_blocked=true WHERE"
                                            + " source_ref=? AND id=ANY(?)",
                                        job.sourceRef(),
                                        missing);
                        db.update(
                                "UPDATE groundedrun.source_run SET hidden=hidden+? WHERE id=?",
                                count,
                                job.id());
                    });
        }

        int skipped = 0;
        for (var entry : entries) {
            var old = current.getOrDefault(entry.key(), renames.get(entry.key()));
            if (old != null
                    && old.withdrawn()
                    && !old.sourceBlocked()
                    && old.sourceId().equals(entry.key())) {
                skipped++;
                continue;
            }
            boolean unchanged =
                    old != null
                            && !entry.revision().isBlank()
                            && entry.revision().equals(old.remoteRevision());
            if (unchanged && !old.sourceBlocked() && old.name().equals(entry.name())) {
                skipped++;
                continue;
            }
            try {
                heartbeat(job);
                byte[] bytes =
                        unchanged && !old.sourceBlocked()
                                ? null
                                : connector.read(connection, entry);
                tx.executeWithoutResult(status -> save(job, source, entry, old, bytes));
            } catch (SourceFailure failure) {
                if (failure.reason == SourceFailure.Reason.LIMITED
                        || failure.reason == SourceFailure.Reason.UNAUTHORIZED) {
                    recordSkipped(job, skipped);
                    throw failure;
                }
                tx.executeWithoutResult(
                        status -> {
                            heartbeat(job);
                            check(job, true);
                            if (failure.reason == SourceFailure.Reason.DENIED && old != null)
                                block(job, old.sourceId());
                            fail(job, entry.name() + " · " + failure.getMessage());
                        });
            } catch (WorkAccess.Revoked stopped) {
                throw stopped;
            } catch (ResponseStatusException failure) {
                fail(job, entry.name() + " · " + failure.getReason());
            } catch (RuntimeException failure) {
                fail(job, entry.name() + " · 无法保存该文档，请检查存储服务后重试");
            }
        }
        recordSkipped(job, skipped);
    }

    private void recordSkipped(Job job, int skipped) {
        if (skipped == 0) return;
        check(job, false);
        db.update(
                "UPDATE groundedrun.source_run SET skipped=skipped+? WHERE id=? AND"
                        + " status='running'",
                skipped,
                job.id());
    }

    // Git has no persistent file ID. A unique removed/added pair with the same blob can be matched
    // safely.
    private Map<String, Existing> renames(
            Map<String, Existing> current, List<Entry> entries, List<Existing> absent) {
        var removed =
                absent.stream()
                        .filter(d -> !d.sourceBlocked())
                        .collect(Collectors.groupingBy(Existing::remoteRevision));
        var added =
                entries.stream()
                        .filter(e -> !current.containsKey(e.key()))
                        .collect(Collectors.groupingBy(Entry::revision));
        var matches = new java.util.HashMap<String, Existing>();
        for (var group : added.values()) {
            var entry = group.getFirst();
            var prior = removed.get(entry.revision());
            if (group.size() == 1
                    && prior != null
                    && prior.size() == 1
                    && extension(entry.name()).equals(extension(prior.getFirst().name()))) {
                matches.put(entry.key(), prior.getFirst());
            }
        }
        return matches;
    }

    private String extension(String path) {
        return path.substring(path.lastIndexOf('.') + 1).toLowerCase(java.util.Locale.ROOT);
    }

    private void save(Job job, Source source, Entry entry, Existing old, byte[] bytes) {
        heartbeat(job);
        UUID document = old == null ? UUID.randomUUID() : old.id();
        if (old == null) {
            db.update(
                    """
                    INSERT INTO groundedrun.document(id,library_id,source_ref,source_type,source_id,name,remote_revision)
                    VALUES (?,?,?,?,?,?,?)
                    """,
                    document,
                    source.libraryId(),
                    source.id(),
                    source.kind(),
                    entry.key(),
                    entry.name(),
                    entry.revision());
        } else {
            db.update(
                    """
                    UPDATE groundedrun.document SET source_id=?,name=?,remote_revision=?,source_blocked=false WHERE id=?
                    """,
                    entry.key(),
                    entry.name(),
                    entry.revision(),
                    document);
        }
        boolean changed =
                bytes != null
                        && (old == null || !old.withdrawn())
                        && knowledge.importRemote(check(job, false), document, entry.filename(), bytes);
        check(job, true);
        boolean updated =
                old != null && (changed || !entry.name().equals(old.name()) || old.sourceBlocked());
        db.update(
                """
                UPDATE groundedrun.source_run SET added=added+?,updated=updated+?,skipped=skipped+? WHERE id=?
                """,
                old == null ? 1 : 0,
                updated ? 1 : 0,
                old != null && !updated ? 1 : 0,
                job.id());
    }

    // This row lock also fences a worker that lost its lease before a remote read completed.
    void heartbeat(Job job) {
        check(job, false);
        if (db.update(
                        "UPDATE groundedrun.source_run SET heartbeat=clock_timestamp() WHERE id=?"
                                + " AND status='running'",
                        job.id())
                == 0) throw new IllegalStateException("同步任务已过期");
    }

    void block(Job job, String key) {
        int hidden =
                db.update(
                        """
                        UPDATE groundedrun.document SET source_blocked=true
                        WHERE source_ref=? AND NOT source_blocked AND (?::text IS NULL OR source_id=?)
                        """,
                        job.sourceRef(),
                        key,
                        key);
        db.update("UPDATE groundedrun.source_run SET hidden=hidden+? WHERE id=?", hidden, job.id());
    }

    void fail(Job job, String message) {
        check(job, false);
        db.update(
                """
                UPDATE groundedrun.source_run SET failures=failures+1,
                error=left(concat_ws(chr(10),error,?::text),3000)
                WHERE id=? AND status='running'
                """,
                message.replace('\0', ' '),
                job.id());
    }
}
