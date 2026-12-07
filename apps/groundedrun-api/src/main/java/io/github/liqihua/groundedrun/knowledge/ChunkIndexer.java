package io.github.liqihua.groundedrun.knowledge;

import io.github.liqihua.groundedrun.retrieval.IndexCatalog;
import io.github.liqihua.groundedrun.retrieval.LocalEmbeddings;
import io.github.liqihua.groundedrun.retrieval.VectorIndex;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

@Component
class ChunkIndexer {
    private static final Logger log = LoggerFactory.getLogger(ChunkIndexer.class);
    private static final int BATCH_SIZE = 16;

    private record Job(UUID id, UUID documentId, String backend, int indexedCount) {}

    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final IndexCatalog catalog;
    private final OriginalFiles originals;

    ChunkIndexer(
            JdbcTemplate db,
            TransactionTemplate transactions,
            IndexCatalog catalog,
            OriginalFiles originals) {
        this.db = db;
        this.transactions = transactions;
        this.catalog = catalog;
        this.originals = originals;
    }

    @Scheduled(fixedDelayString = "${groundedrun.index-delay-ms:1000}")
    public void processBatch() {
        catalog.reconcile();
        transactions.executeWithoutResult(
                tx -> {
                    String active =
                            db.queryForObject(
                                    "SELECT active_backend FROM groundedrun.vector_settings FOR"
                                        + " SHARE",
                                    String.class);
                    var jobs =
                            db.query(
                                    """
                                    SELECT v.id,v.document_id,j.backend,j.indexed_count FROM groundedrun.version_index j
                                    JOIN groundedrun.document_version v ON v.id=j.version_id
                                    WHERE j.backend IN (?,?) AND j.state='pending' ORDER BY v.created_at,v.number,j.backend
                                    LIMIT 1 FOR UPDATE OF j,v SKIP LOCKED
                                    """,
                                    DataClassRowMapper.newInstance(Job.class),
                                    active,
                                    catalog.target());
                    if (jobs.isEmpty()) return;
                    var job = jobs.getFirst();
                    Object savepoint = tx.createSavepoint();
                    try {
                        index(job);
                    } catch (RuntimeException e) {
                        tx.rollbackToSavepoint(savepoint);
                        String reason =
                                e instanceof ResponseStatusException failure
                                        ? failure.getReason()
                                        : e.getMessage();
                        log.warn("Index failed for {} on {}", job.id(), job.backend(), e);
                        db.update(
                                """
                                UPDATE groundedrun.version_index SET state='failed',error=left(?,500) WHERE version_id=? AND backend=?
                                """,
                                reason == null ? "索引处理失败" : reason,
                                job.id(),
                                job.backend());
                    } finally {
                        tx.releaseSavepoint(savepoint);
                    }
                });
    }

    private void index(Job job) {
        int total =
                db.queryForObject(
                        "SELECT count(*) FROM groundedrun.chunk WHERE version_id=?",
                        Integer.class,
                        job.id());
        if (total == 0) {
            var file = originals.read(job.documentId(), job.id());
            String text = new String(file.bytes(), StandardCharsets.UTF_8);
            var chunks =
                    TextSplitter.split(
                            text,
                            file.originalName().toLowerCase(java.util.Locale.ROOT).endsWith(".md"));
            if (chunks.isEmpty()) throw new IllegalStateException("文件没有可切分的正文");
            int[] ordinal = {0};
            db.batchUpdate(
                    """
                    INSERT INTO groundedrun.chunk(id,version_id,ordinal,heading,start_offset,end_offset,body) VALUES (?,?,?,?,?,?,?)
                    """,
                    chunks,
                    256,
                    (ps, c) -> {
                        ps.setObject(1, c.id());
                        ps.setObject(2, job.id());
                        ps.setInt(3, ++ordinal[0]);
                        ps.setString(4, c.heading());
                        ps.setInt(5, c.startOffset());
                        ps.setInt(6, c.endOffset());
                        ps.setString(7, text.substring(c.startOffset(), c.endOffset()));
                    });
            // Commit stable chunk IDs before any external write; a lost acknowledgement can then be
            // replayed safely.
            return;
        }
        var chunks =
                db.query(
                        """
                        SELECT id,heading,start_offset,end_offset,body FROM groundedrun.chunk WHERE version_id=? AND ordinal>?
                        ORDER BY ordinal LIMIT ?
                        """,
                        (rs, i) ->
                                new Pending(
                                        rs.getObject(1, UUID.class),
                                        rs.getString(2),
                                        rs.getInt(3),
                                        rs.getInt(4),
                                        rs.getString(5)),
                        job.id(),
                        job.indexedCount(),
                        BATCH_SIZE);
        String legacy =
                chunks.stream().anyMatch(c -> c.body() == null)
                        ? new String(
                                originals.read(job.documentId(), job.id()).bytes(),
                                StandardCharsets.UTF_8)
                        : "";
        List<VectorIndex.Passage> batch =
                chunks.stream()
                        .map(
                                c -> {
                                    String body = c.body();
                                    if (body == null) {
                                        body = legacy.substring(c.start(), c.end());
                                        db.update(
                                                "UPDATE groundedrun.chunk SET body=? WHERE id=?",
                                                body,
                                                c.id());
                                    }
                                    String input =
                                            c.heading().isBlank()
                                                    ? body
                                                    : c.heading() + "\n" + body;
                                    String key =
                                            KnowledgeService.digest(
                                                    (LocalEmbeddings.REVISION + "\0" + input)
                                                            .getBytes(StandardCharsets.UTF_8));
                                    return new VectorIndex.Passage(c.id(), body, input, key);
                                })
                        .toList();
        var index = catalog.index(job.backend());
        if (!batch.isEmpty()) index.write(job.id(), batch);
        int indexed = job.indexedCount() + batch.size();
        boolean complete = indexed == total;
        if (complete && index.count(job.id()) != total) {
            index.clear(job.id());
            db.update(
                    """
                    UPDATE groundedrun.version_index SET indexed_count=0,state='failed',error='片段数量校验失败，请重试重建'
                    WHERE version_id=? AND backend=?
                    """,
                    job.id(),
                    job.backend());
            return;
        }
        db.update(
                "UPDATE groundedrun.version_index SET indexed_count=?,state=? WHERE version_id=?"
                    + " AND backend=?",
                indexed,
                complete ? "ready" : "pending",
                job.id(),
                job.backend());
    }

    private record Pending(UUID id, String heading, int start, int end, String body) {}
}
