package io.github.liqihua.groundedrun.retrieval;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class IndexCatalog {
    public record Status(String active, String target, int pending, int failed) {}

    private final JdbcTemplate db;
    private final Map<String, VectorIndex> indexes;
    private final String target;

    public IndexCatalog(
            JdbcTemplate db,
            List<VectorIndex> adapters,
            @Value("${groundedrun.vector-backend}") String target) {
        this.db = db;
        this.indexes =
                adapters.stream()
                        .collect(Collectors.toMap(VectorIndex::backend, Function.identity()));
        if (!indexes.containsKey(target)) throw new IllegalArgumentException("未知向量后端 " + target);
        this.target = target;
    }

    public String target() {
        return target;
    }

    public VectorIndex index(String backend) {
        return indexes.get(backend);
    }

    public String active() {
        return db.queryForObject(
                "SELECT coalesce(active_backend,?) FROM groundedrun.vector_settings",
                String.class,
                target);
    }

    public void enqueue(UUID version) {
        String active =
                db.queryForObject(
                        "SELECT coalesce(active_backend,?) FROM groundedrun.vector_settings FOR"
                            + " SHARE",
                        String.class,
                        target);
        db.update(
                """
                INSERT INTO groundedrun.version_index(version_id,backend) VALUES (?,?),(?,?) ON CONFLICT DO NOTHING
                """,
                version,
                active,
                version,
                target);
    }

    @Transactional
    public void reconcile() {
        String active =
                db.queryForObject(
                        "SELECT active_backend FROM groundedrun.vector_settings FOR UPDATE",
                        String.class);
        if (target.equals(active)) return;
        if (active != null) {
            // Build both the latest upload and the currently published version (they may differ).
            db.update(
                    """
                    INSERT INTO groundedrun.version_index(version_id,backend)
                    SELECT id,? FROM (
                      (SELECT DISTINCT ON (v.document_id) v.id FROM groundedrun.document_version v
                       JOIN groundedrun.readable_document d ON d.id=v.document_id WHERE d.withdrawn_at IS NULL ORDER BY v.document_id,v.number DESC)
                      UNION
                      (SELECT DISTINCT ON (v.document_id) v.id FROM groundedrun.document_version v
                       JOIN groundedrun.readable_document d ON d.id=v.document_id
                       JOIN groundedrun.version_index j ON j.version_id=v.id WHERE d.withdrawn_at IS NULL AND j.backend=? AND j.state='ready'
                       ORDER BY v.document_id,v.number DESC)
                    ) candidates ON CONFLICT DO NOTHING
                    """,
                    target,
                    active);
            boolean gap =
                    Boolean.TRUE.equals(
                            db.queryForObject(
                                    """
                                    SELECT EXISTS(SELECT 1 FROM groundedrun.document_version old
                                      JOIN groundedrun.readable_document d ON d.id=old.document_id
                                      JOIN groundedrun.version_index a ON a.version_id=old.id WHERE d.withdrawn_at IS NULL AND a.backend=? AND a.state='ready'
                                      AND NOT EXISTS(SELECT 1 FROM groundedrun.document_version v JOIN groundedrun.version_index b ON b.version_id=v.id
                                        WHERE v.document_id=old.document_id AND v.number>=old.number AND b.backend=? AND b.state='ready'))
                                    """,
                                    Boolean.class,
                                    active,
                                    target));
            if (gap) return;
        }
        db.update("UPDATE groundedrun.vector_settings SET active_backend=?", target);
    }

    public Status status(UUID library) {
        String active = active();
        return db.queryForObject(
                """
                SELECT count(*) FILTER(WHERE state='pending' AND v.parse_state<>'failed'),count(*) FILTER(WHERE state='failed')
                FROM groundedrun.version_index j JOIN groundedrun.document_version v ON v.id=j.version_id
                JOIN groundedrun.readable_document d ON d.id=v.document_id WHERE j.backend=? AND d.library_id=? AND d.withdrawn_at IS NULL
                """,
                (rs, i) -> new Status(active, target, rs.getInt(1), rs.getInt(2)),
                target, library);
    }

    public int retryTarget(UUID library) {
        return db.update("""
            UPDATE groundedrun.version_index j SET state='pending',error=NULL
            FROM groundedrun.document_version v JOIN groundedrun.readable_document d ON d.id=v.document_id
            WHERE v.id=j.version_id AND j.backend=? AND j.state='failed' AND d.library_id=? AND d.withdrawn_at IS NULL
            """, target, library);
    }
}
