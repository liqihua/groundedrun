package io.github.liqihua.groundedrun.experience;

import io.github.liqihua.groundedrun.retrieval.ExperienceVectors;
import io.github.liqihua.groundedrun.retrieval.IndexCatalog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
class ExperienceIndexer {
    private static final Logger log = LoggerFactory.getLogger(ExperienceIndexer.class);
    private final AtomicBoolean busy = new AtomicBoolean();
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final IndexCatalog catalog;
    private final ExperienceVectors vectors;

    ExperienceIndexer(JdbcTemplate db, TransactionTemplate tx, ObjectMapper json,
                      IndexCatalog catalog, ExperienceVectors vectors) {
        this.db = db;
        this.tx = tx;
        this.json = json;
        this.catalog = catalog;
        this.vectors = vectors;
    }

    @Scheduled(fixedDelayString = "${groundedrun.experience.index-delay-ms:2000}")
    void poll() {
        if (!busy.compareAndSet(false, true)) return;
        Thread.startVirtualThread(() -> {
            try {
                reconcile();
            } catch (RuntimeException e) {
                log.warn("Experience indexing delayed ({})", e.getClass().getSimpleName());
            } finally {
                busy.set(false);
            }
        });
    }

    private record Job(UUID vector, String backend, String content, boolean ready) {}

    private void reconcile() {
        String active = catalog.active();
        // Backfill on upgrade, restored access and backend changes. Documents switch independently.
        db.update("""
                INSERT INTO groundedrun.experience_index(experience_id,version,backend)
                SELECT r.id,r.version,b.backend FROM groundedrun.recallable_experience r
                CROSS JOIN (SELECT ?::text backend UNION SELECT ?::text) b
                WHERE NOT EXISTS (SELECT 1 FROM groundedrun.experience_index i
                    WHERE i.experience_id=r.id AND i.version=r.version AND i.backend=b.backend)
                ON CONFLICT DO NOTHING
                """, active, catalog.target());
        for (int n = 0; n < 16; n++) {
            boolean processed = Boolean.TRUE.equals(tx.execute(status -> {
                var jobs = db.query("""
                        SELECT i.vector_id,i.backend,r.content,i.state='ready' FROM groundedrun.experience_index i
                        LEFT JOIN groundedrun.recallable_experience r ON r.id=i.experience_id AND r.version=i.version
                        WHERE i.retry_at<=now() AND (r.id IS NULL OR (i.state='pending' AND i.backend IN (?,?)))
                        ORDER BY i.retry_at,i.vector_id LIMIT 1 FOR UPDATE OF i SKIP LOCKED
                        """, (rs, k) -> new Job(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getBoolean(4)),
                        active, catalog.target());
                if (jobs.isEmpty()) return false;
                var job = jobs.getFirst();
                if (job.content() == null && job.ready()) {
                    // Commit the loss of readiness before doing remote I/O. If access is restored
                    // during cleanup, readers must not see a ready vector that is being deleted.
                    // The next transaction rechecks visibility and either clears or upserts it.
                    db.update("""
                            UPDATE groundedrun.experience_index i SET state='pending'
                            WHERE i.vector_id=? AND NOT EXISTS (
                                SELECT 1 FROM groundedrun.recallable_experience r
                                WHERE r.id=i.experience_id AND r.version=i.version)
                            """, job.vector());
                    return true;
                }
                // A pgvector write error aborts the SQL transaction until we roll back to the savepoint.
                var savepoint = status.createSavepoint();
                try {
                    if (job.content() == null) {
                        vectors.clear(job.backend(), job.vector());
                        db.update("DELETE FROM groundedrun.experience_index WHERE vector_id=?", job.vector());
                    } else {
                        var content = json.readValue(job.content(), ExperienceStore.Content.class);
                        vectors.put(job.backend(), job.vector(), content.name() + "\n" + content.scenario());
                        db.update("UPDATE groundedrun.experience_index SET state='ready' WHERE vector_id=?", job.vector());
                    }
                } catch (RuntimeException ex) {
                    status.rollbackToSavepoint(savepoint);
                    log.warn("Experience vector {} on {} failed ({})", job.vector(), job.backend(), ex.getClass().getSimpleName());
                    db.update("""
                            UPDATE groundedrun.experience_index SET state='failed',retry_at=now()+interval '1 minute'
                            WHERE vector_id=?
                            """, job.vector());
                } finally {
                    status.releaseSavepoint(savepoint);
                }
                return true;
            }));
            if (!processed) return;
        }
    }
}
