package io.github.liqihua.groundedrun.knowledge;

import io.github.liqihua.groundedrun.access.WorkAccess;
import io.github.liqihua.groundedrun.access.LibraryAccess;
import io.github.liqihua.groundedrun.access.LibraryScope;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

@Component
class VersionParser {
    private static final Logger log = LoggerFactory.getLogger(VersionParser.class);

    private record Job(UUID id, UUID documentId, String sha256, UUID library, String ticket) {}

    private final JdbcTemplate db;
    private final OriginalFiles originals;
    private final TransactionTemplate transactions;
    private final ObjectMapper json;
    private final WorkAccess work;

    VersionParser(WorkAccess work,
            JdbcTemplate db,
            OriginalFiles originals,
            TransactionTemplate transactions,
            ObjectMapper json) {
        this.work = work;
        this.db = db;
        this.originals = originals;
        this.transactions = transactions;
        this.json = json;
    }

    @Scheduled(fixedDelayString = "${groundedrun.index-delay-ms:1000}")
    public void process() {
        transactions.executeWithoutResult(
                tx -> {
                    var jobs =
                            db.query(
                                    """
                                    SELECT v.id,v.document_id,v.sha256,d.library_id,v.work_scope
                                    FROM groundedrun.document_version v JOIN groundedrun.document d ON d.id=v.document_id
                                    WHERE v.parse_state='pending'
                                    ORDER BY v.created_at,v.id LIMIT 1 FOR UPDATE OF v SKIP LOCKED
                                    """,
                                    (rs, i) ->
                                            new Job(
                                                    rs.getObject(1, UUID.class),
                                                    rs.getObject(2, UUID.class),
                                                    rs.getString(3), rs.getObject(4, UUID.class), rs.getString(5)));
                    if (jobs.isEmpty()) return;
                    var job = jobs.getFirst();
                    var point = tx.createSavepoint();
                    try {
                        LibraryScope scope = work.decode(job.ticket(), job.library());
                        work.check(scope, LibraryAccess.Role.EDITOR);
                        var file = originals.read(job.documentId(), job.id());
                        if (!KnowledgeService.digest(file.bytes()).equals(job.sha256()))
                            throw new IllegalArgumentException("原件完整性校验失败，请恢复对应版本的原件后重试");
                        var parsed = DocumentParser.parse(file.originalName(), file.bytes());
                        db.update(
                                "INSERT INTO groundedrun.parsed_document(version_id,body) VALUES"
                                    + " (?,?)",
                                job.id(),
                                parsed.text());
                        int[] ordinal = {0};
                        db.batchUpdate(
                                """
                                INSERT INTO groundedrun.chunk(id,version_id,ordinal,heading,start_offset,end_offset,body,location)
                                VALUES (?,?,?,?,?,?,?,?::jsonb)
                                """,
                                parsed.chunks(),
                                256,
                                (ps, c) -> {
                                    ps.setObject(1, c.id());
                                    ps.setObject(2, job.id());
                                    ps.setInt(3, ++ordinal[0]);
                                    ps.setString(4, c.heading());
                                    ps.setInt(5, c.startOffset());
                                    ps.setInt(6, c.endOffset());
                                    ps.setString(
                                            7,
                                            parsed.text()
                                                    .substring(c.startOffset(), c.endOffset()));
                                    ps.setString(8, json.writeValueAsString(c.location()));
                                });
                        work.fence(scope, LibraryAccess.Role.EDITOR);
                        db.update(
                                "UPDATE groundedrun.document_version SET"
                                    + " parse_state='ready',parse_error=NULL WHERE id=?",
                                job.id());
                    } catch (Exception e) {
                        tx.rollbackToSavepoint(point);
                        log.warn("Parsing failed for version {}", job.id(), e);
                        String reason =
                                switch (e) {
                                    case ResponseStatusException failure -> failure.getReason();
                                    case DataAccessException ignored -> "解析结果未能保存，请恢复数据库后重试";
                                    case IllegalArgumentException failure -> failure.getMessage();
                                    default -> "文件无法解析，请检查格式、加密状态或文件是否损坏";
                                };
                        db.update(
                                "UPDATE groundedrun.document_version SET"
                                    + " parse_state='failed',parse_error=left(?,500) WHERE id=?",
                                reason == null ? "解析失败" : reason.replace('\0', ' '),
                                job.id());
                    } finally {
                        tx.releaseSavepoint(point);
                    }
                });
    }
}
