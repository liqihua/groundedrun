package io.github.liqihua.groundedrun.sources;

import io.github.liqihua.groundedrun.access.WorkAccess;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
class SourceWorker {
    record Job(UUID id, UUID sourceRef, UUID libraryId, String actor, String ticket) {}

    private static final Logger log = LoggerFactory.getLogger(SourceWorker.class);
    private final AtomicBoolean busy = new AtomicBoolean();
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final SourceSync sync;
    private final SourceManager manager;

    SourceWorker(JdbcTemplate db, TransactionTemplate tx, SourceSync sync, SourceManager manager) {
        this.db = db;
        this.tx = tx;
        this.sync = sync;
        this.manager = manager;
    }

    @Scheduled(fixedDelayString = "${groundedrun.sources.poll-ms:2000}")
    public void poll() {
        if (!busy.compareAndSet(false, true)) return;
        // Remote requests must not occupy the scheduler used by parsing, indexing and chat.
        Thread.startVirtualThread(
                () -> {
                    try {
                        Job job = tx.execute(status -> claim());
                        if (job != null) {
                            try {
                                run(job);
                            } catch (WorkAccess.Revoked e) {
                                revoked(job);
                            }
                        }
                    } catch (RuntimeException e) {
                        log.error("Knowledge sync worker interrupted", e);
                    } finally {
                        busy.set(false);
                    }
                });
    }

    private void revoked(Job job) {
        db.update("""
                UPDATE groundedrun.source_run SET status='failed',finished_at=now(),
                    failures=failures+1,error='执行权限已变化，请重新同步'
                WHERE id=? AND status IN ('queued','running')
                """, job.id());
    }

    private Job claim() {
        db.update(
                """
                WITH expired AS (
                    UPDATE groundedrun.source_run SET status='failed',finished_at=now(),failures=failures+1,
                        error='同步中断，已自动安排恢复' WHERE status='running' AND heartbeat<now()-interval '3 minutes'
                    RETURNING source_ref,requested_by,work_scope
                )
                INSERT INTO groundedrun.source_run(id,source_ref,trigger_type,requested_by,work_scope)
                SELECT gen_random_uuid(),source_ref,'recovery',requested_by,work_scope FROM expired ON CONFLICT DO NOTHING
                """);
        db.update(
                """
                INSERT INTO groundedrun.source_run(id,source_ref,trigger_type,work_scope)
                SELECT gen_random_uuid(),s.id,'scheduled',a.service_scope FROM groundedrun.knowledge_source s
                JOIN groundedrun.active_library a ON a.library_id=s.library_id
                WHERE enabled AND next_run_at<=now()
                  AND NOT EXISTS (SELECT 1 FROM groundedrun.source_run r WHERE r.source_ref=s.id AND r.status IN ('queued','running'))
                ORDER BY next_run_at LIMIT 20 FOR UPDATE OF s SKIP LOCKED
                ON CONFLICT DO NOTHING
                """);
        var jobs =
                db.query(
                        """
                        SELECT r.id,r.source_ref,s.library_id,r.requested_by,r.work_scope FROM groundedrun.source_run r
                        JOIN groundedrun.knowledge_source s ON s.id=r.source_ref
                        WHERE r.status='queued' AND s.enabled ORDER BY r.created_at,r.id LIMIT 1 FOR UPDATE OF r SKIP LOCKED
                        """,
                        (r,i) -> new Job(r.getObject(1,UUID.class),r.getObject(2,UUID.class),
                                r.getObject(3,UUID.class),r.getString(4),r.getString(5)));
        if (jobs.isEmpty()) return null;
        Job job = jobs.getFirst();
        try {
            sync.check(job, true);
        } catch (WorkAccess.Revoked denied) {
            revoked(job);
            return null;
        }
        db.update(
                "UPDATE groundedrun.source_run SET status='running', heartbeat=now() WHERE id=?",
                job.id());
        return job;
    }

    private void run(Job job) {
        sync.check(job, false);
        try {
            sync.execute(job, manager.get(job.libraryId(), job.sourceRef(), false));
        } catch (SourceFailure failure) {
            tx.executeWithoutResult(
                    status -> {
                        sync.heartbeat(job);
                        sync.check(job, true);
                        if (failure.reason == SourceFailure.Reason.DENIED
                                || failure.reason == SourceFailure.Reason.UNAUTHORIZED)
                            sync.block(job, null);
                        sync.fail(job, failure.getMessage());
                    });
        } catch (WorkAccess.Revoked stopped) {
            throw stopped;
        } catch (RuntimeException failure) {
            log.warn("Sync run {} failed: {}", job.id(), failure.getClass().getSimpleName());
            sync.fail(job, "同步中断，请检查存储服务后重试");
        }
        tx.executeWithoutResult(
                status -> {
                    sync.check(job, true);
                    if (db.update(
                                    """
                                    UPDATE groundedrun.source_run SET status=CASE WHEN failures>0 THEN 'failed' ELSE 'success' END,
                                        finished_at=now() WHERE id=? AND status='running'
                                    """,
                                    job.id())
                            == 1) manager.schedule(job.sourceRef());
                });
    }
}
