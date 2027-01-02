package io.github.liqihua.groundedrun.knowledge;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Component
class OriginalCleanup {
    private final JdbcTemplate db;
    private final LocalOriginalStore local;
    private final MinioOriginalStore minio;

    OriginalCleanup(JdbcTemplate db, LocalOriginalStore local, MinioOriginalStore minio) {
        this.db = db;
        this.local = local;
        this.minio = minio;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lock(String key) {
        db.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", key);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public UUID stage(OriginalFiles.Location location) {
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO groundedrun.original_cleanup(id,backend,bucket,storage_key) VALUES (?,?,?,?)",
                id, location.storageBackend(), location.storageBucket(), location.storageKey());
        return id;
    }

    private record Item(UUID id, String backend, String bucket, String key) {}

    @Scheduled(fixedDelay = 5000)
    @Transactional
    public void collect() {
        var pending = db.query("""
                SELECT id,backend,bucket,storage_key FROM groundedrun.original_cleanup
                WHERE retry_at<=now() ORDER BY retry_at LIMIT 10 FOR UPDATE SKIP LOCKED
                """, (r,i) -> new Item(r.getObject(1,UUID.class), r.getString(2), r.getString(3), r.getString(4)));
        for (var item : pending) {
            // Never wait on an uploader holding the key while we hold the marker.
            if (!db.queryForObject("SELECT pg_try_advisory_xact_lock(hashtextextended(?,0))", Boolean.class, item.key()))
                continue;
            if (!db.queryForObject("""
                    SELECT EXISTS(SELECT FROM groundedrun.document_version
                    WHERE storage_backend=? AND storage_bucket IS NOT DISTINCT FROM ? AND storage_key=?)
                    """, Boolean.class, item.backend(), item.bucket(), item.key())) {
                try {
                    OriginalStore store = item.backend().equals("local") ? local : minio;
                    store.remove(item.bucket(), item.key());
                } catch (RuntimeException failure) {
                    db.update("UPDATE groundedrun.original_cleanup SET retry_at=now()+interval '1 minute' WHERE id=?", item.id());
                    continue;
                }
            }
            db.update("DELETE FROM groundedrun.original_cleanup WHERE id=?", item.id());
        }
    }
}
