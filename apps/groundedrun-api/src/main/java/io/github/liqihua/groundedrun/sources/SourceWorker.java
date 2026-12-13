package io.github.liqihua.groundedrun.sources;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
class SourceWorker {
    record Job(UUID id, UUID sourceRef, UUID libraryId) {}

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
                        if (job != null) run(job);
                    } catch (RuntimeException e) {
                        log.error("Knowledge sync worker interrupted", e);
                    } finally {
                        busy.set(false);
                    }
                });
    }

    private Job claim() {
        db.update(
                """
                WITH expired AS (
                    UPDATE groundedrun.source_run SET status='failed',finished_at=now(),failures=failures+1,
                        error='同步中断，已自动安排恢复' WHERE status='running' AND heartbeat<now()-interval '3 minutes'
                    RETURNING source_ref
                )
                INSERT INTO groundedrun.source_run(id,source_ref,trigger_type)
                SELECT gen_random_uuid(), source_ref,'recovery' FROM expired ON CONFLICT DO NOTHING
                """);
        db.update(
                """
                INSERT INTO groundedrun.source_run(id,source_ref,trigger_type)
                SELECT gen_random_uuid(),s.id,'scheduled' FROM groundedrun.knowledge_source s
                WHERE enabled AND next_run_at<=now()
                  AND NOT EXISTS (SELECT 1 FROM groundedrun.source_run r WHERE r.source_ref=s.id AND r.status IN ('queued','running'))
                ORDER BY next_run_at LIMIT 20 FOR UPDATE SKIP LOCKED
                ON CONFLICT DO NOTHING
                """);
        var jobs =
                db.query(
                        """
                        SELECT r.id,r.source_ref,s.library_id FROM groundedrun.source_run r
                        JOIN groundedrun.knowledge_source s ON s.id=r.source_ref
                        WHERE r.status='queued' AND s.enabled ORDER BY r.created_at,r.id LIMIT 1 FOR UPDATE OF r SKIP LOCKED
                        """,
                        DataClassRowMapper.newInstance(Job.class));
        if (jobs.isEmpty()) return null;
        Job job = jobs.getFirst();
        db.update(
                "UPDATE groundedrun.source_run SET status='running', heartbeat=now() WHERE id=?",
                job.id());
        return job;
    }

    private void run(Job job) {
        try {
            sync.execute(job, manager.get(job.libraryId(), job.sourceRef(), false));
        } catch (SourceFailure failure) {
            tx.executeWithoutResult(
                    status -> {
                        sync.heartbeat(job);
                        if (failure.reason == SourceFailure.Reason.DENIED
                                || failure.reason == SourceFailure.Reason.UNAUTHORIZED)
                            sync.block(job, null);
                        sync.fail(job, failure.getMessage());
                    });
        } catch (RuntimeException failure) {
            log.warn("Sync run {} failed: {}", job.id(), failure.getClass().getSimpleName());
            sync.fail(job, "同步中断，请检查存储服务后重试");
        }
        tx.executeWithoutResult(
                status -> {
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
