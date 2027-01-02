package io.github.liqihua.groundedrun.knowledge;

import io.github.liqihua.groundedrun.access.WorkAccess;
import io.github.liqihua.groundedrun.access.LibraryAccess;
import io.github.liqihua.groundedrun.access.LibraryScope;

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

    private record Job(UUID id, UUID documentId, String backend, int indexedCount, UUID libraryId, String ticket) {}

    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final IndexCatalog catalog;
    private final OriginalFiles originals;
    private final WorkAccess work;

    ChunkIndexer(WorkAccess work,
            JdbcTemplate db,
            TransactionTemplate transactions,
            IndexCatalog catalog,
            OriginalFiles originals) {
        this.work = work;
        this.db = db;
        this.transactions = transactions;
        this.catalog = catalog;
        this.originals = originals;
    }

    @Scheduled(fixedDelayString = "${groundedrun.index-delay-ms:1000}")
    public void processBatch() {
        cleanup();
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
                                    SELECT v.id,v.document_id,j.backend,j.indexed_count,d.library_id,j.work_scope AS ticket FROM groundedrun.version_index j
                                    JOIN groundedrun.document_version v ON v.id=j.version_id
                                    JOIN groundedrun.document d ON d.id=v.document_id
                                    WHERE NOT j.cleanup_pending AND v.parse_state IN ('legacy','ready') AND j.backend IN (?,?) AND j.state='pending' ORDER BY v.created_at,v.number,j.backend
                                    LIMIT 1 FOR UPDATE OF j,v SKIP LOCKED
                                    """,
                                    DataClassRowMapper.newInstance(Job.class),
                                    active,
                                    catalog.target());
                    if (jobs.isEmpty()) return;
                    var job = jobs.getFirst();
                    Object savepoint = tx.createSavepoint();
                    try {
                        LibraryScope scope = work.decode(job.ticket(), job.libraryId());
                        work.check(scope, LibraryAccess.Role.EDITOR);
                        index(job, scope);
                        work.fence(scope, LibraryAccess.Role.EDITOR);
                    } catch (RuntimeException e) {
                        tx.rollbackToSavepoint(savepoint);
                        String reason =
                                e instanceof ResponseStatusException failure
                                        ? failure.getReason()
                                        : e.getMessage();
                        log.warn("Index failed for {} on {}", job.id(), job.backend(), e);
                        db.update(
                                """
                                UPDATE groundedrun.version_index SET state='failed',cleanup_pending=true,error=left(?,500) WHERE version_id=? AND backend=?
                                """,
                                reason == null ? "索引处理失败" : reason,
                                job.id(),
                                job.backend());
                    } finally {
                        tx.releaseSavepoint(savepoint);
                    }
                });
    }

    // External writes are not rolled back by SQL. A failed job cannot be retried or
    // published until its own postings have been removed, including after restart.
    private void cleanup() {
        transactions.executeWithoutResult(tx -> {
            var jobs = db.query("""
                    SELECT version_id,backend FROM groundedrun.version_index
                    WHERE cleanup_pending AND cleanup_after<=now()
                    ORDER BY cleanup_after LIMIT 1 FOR UPDATE SKIP LOCKED
                    """, (rs, i) -> new Cleanup(rs.getObject(1, UUID.class), rs.getString(2)));
            if (jobs.isEmpty()) return;
            var job = jobs.getFirst();
            var point = tx.createSavepoint();
            try {
                catalog.index(job.backend()).clear(job.id());
                db.update("""
                        UPDATE groundedrun.version_index SET cleanup_pending=false,indexed_count=0
                        WHERE version_id=? AND backend=?
                        """, job.id(), job.backend());
            } catch (RuntimeException failure) {
                tx.rollbackToSavepoint(point);
                db.update("""
                        UPDATE groundedrun.version_index SET cleanup_after=now()+interval '1 minute'
                        WHERE version_id=? AND backend=?
                        """, job.id(), job.backend());
                log.warn("Vector cleanup deferred for {}", job.id());
            }
        });
    }

    private record Cleanup(UUID id, String backend) {}

    private void index(Job job, LibraryScope scope) {
        int total =
                db.queryForObject(
                        "SELECT count(*) FROM groundedrun.chunk WHERE version_id=?",
                        Integer.class,
                        job.id());
        if (total == 0) throw new IllegalStateException("缺少已解析的片段");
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
        if (!batch.isEmpty()) index.write(job.id(), batch, scope);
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
