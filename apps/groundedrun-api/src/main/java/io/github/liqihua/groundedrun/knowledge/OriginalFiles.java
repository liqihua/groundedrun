package io.github.liqihua.groundedrun.knowledge;

import io.github.liqihua.groundedrun.access.WorkAccess;
import io.github.liqihua.groundedrun.access.LibraryAccess;
import io.github.liqihua.groundedrun.access.LibraryScope;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@Component
class OriginalFiles {
    record Location(String storageBackend, String storageBucket, String storageKey) {}

    record File(String originalName, byte[] bytes) {}

    private record Stored(
            String originalName,
            String sha256,
            String storageBackend,
            String storageBucket,
            String storageKey) {}

    private final OriginalCleanup cleanup;
    private final LocalOriginalStore local;
    private final MinioOriginalStore minio;
    private final JdbcTemplate db;
    private final String backend;
    private final String bucket;
    private final WorkAccess work;

    OriginalFiles(WorkAccess work,
            OriginalCleanup cleanup, LocalOriginalStore local,
            MinioOriginalStore minio,
            JdbcTemplate db,
            @Value("${groundedrun.storage}") String backend,
            @Value("${groundedrun.minio.bucket}") String bucket) {
        this.work = work;
        if (!backend.equals("local") && !backend.equals("minio"))
            throw new IllegalArgumentException("未知原件存储 " + backend);
        this.cleanup = cleanup;
        this.local = local;
        this.minio = minio;
        this.db = db;
        this.backend = backend;
        this.bucket = bucket;
    }

    Location save(String hash, byte[] bytes) {
        String key = "sha256/" + hash.substring(0, 2) + "/" + hash;
        var location = new Location(backend, backend.equals("minio") ? bucket : null, key);
        write(location, bytes);
        return location;
    }

    private void write(Location location, byte[] bytes) {
        cleanup.lock(location.storageKey());
        UUID marker = cleanup.stage(location);
        store(location.storageBackend()).put(location.storageBucket(), location.storageKey(), bytes);
        // Deleted only on commit. A rollback or process crash leaves a durable cleanup record.
        db.update("DELETE FROM groundedrun.original_cleanup WHERE id=?", marker);
    }

    private OriginalStore store(String name) {
        return name.equals("minio") ? minio : local;
    }

    private Stored stored(UUID document, UUID version, boolean lock) {
        return db
                .query(
                        """
                        SELECT original_name, sha256, storage_backend, storage_bucket, storage_key FROM groundedrun.document_version
                        WHERE document_id=? AND id=?
                        """
                                + (lock ? " FOR UPDATE" : ""),
                        DataClassRowMapper.newInstance(Stored.class),
                        document,
                        version)
                .stream()
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到文档版本"));
    }

    File read(UUID document, UUID version) {
        var row = stored(document, version, false);
        return new File(
                row.originalName(),
                store(row.storageBackend()).read(row.storageBucket(), row.storageKey()));
    }

    @Transactional
    public void migrate(LibraryScope scope, UUID document, UUID version) {
        var row = stored(document, version, true);
        if (row.storageBackend().equals("minio")) return;
        byte[] bytes = local.read(null, row.storageKey());
        if (!KnowledgeService.digest(bytes).equals(row.sha256()))
            throw new IllegalStateException("本地原件校验失败");
        write(new Location("minio", bucket, row.storageKey()), bytes);
        if (!KnowledgeService.digest(minio.read(bucket, row.storageKey())).equals(row.sha256())) {
            throw new IllegalStateException("MinIO 原件回读校验失败");
        }
        work.fence(scope, LibraryAccess.Role.OWNER);
        db.update(
                "UPDATE groundedrun.document_version SET storage_backend='minio', storage_bucket=?"
                    + " WHERE id=?",
                bucket,
                version);
    }
}
