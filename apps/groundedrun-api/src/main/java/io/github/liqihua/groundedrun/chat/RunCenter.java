package io.github.liqihua.groundedrun.chat;

import io.github.liqihua.groundedrun.access.WorkAccess;
import io.github.liqihua.groundedrun.access.LibraryAccess;

import io.github.liqihua.groundedrun.access.LibraryScope;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/chat/runs")
class RunCenter {
    private static final Set<String> REASONS = Set.of(
            "incorrect", "citation", "missed", "incomplete", "refusal", "misunderstood", "other");
    private static final String SCOPE = " FROM groundedrun.personal_run WHERE library_id=? AND username=?";
    private final JdbcTemplate db;
    private final WorkAccess work;

    RunCenter(WorkAccess work, JdbcTemplate db) {
        this.work = work;
        this.db = db;
    }

    record CorrectionSource(UUID documentId, String documentName, UUID versionId, int versionNumber,
                            UUID chunkId, int ordinal, String heading) {}
    record Feedback(String rating, String reason, String correction, String note, CorrectionSource source,
                    OffsetDateTime updatedAt) {}
    record Edit(String rating, String reason, String correction, String note, UUID chunkId) {}
    record Summary(UUID runId, String question, String model, String status, OffsetDateTime createdAt,
                   Double durationMs, Double firstTokenMs, Integer inputTokens, Integer outputTokens,
                   String rating, String reason) {}
    record Page(List<Summary> items, long total) {}

    static Feedback feedback(ResultSet row) throws SQLException {
        if (row.getString("rating") == null) return null;
        UUID chunk = row.getObject("chunk_id", UUID.class);
        CorrectionSource source = chunk == null ? null : new CorrectionSource(
                row.getObject("document_id", UUID.class), row.getString("document_name"),
                row.getObject("version_id", UUID.class), row.getInt("version_number"),
                chunk, row.getInt("ordinal"), row.getString("heading"));
        return new Feedback(row.getString("rating"), row.getString("reason"), row.getString("correction"),
                row.getString("note"), source, row.getObject("feedback_at", OffsetDateTime.class));
    }

    @GetMapping
    Page list(@RequestAttribute("scope") LibraryScope scope,
              @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size,
              @RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String model,
              @RequestParam(defaultValue = "") String status, @RequestParam(defaultValue = "") String feedback,
              @RequestParam(required = false) OffsetDateTime from,
              @RequestParam(required = false) OffsetDateTime to) {
        if (size < 1 || size > 100 || page < 1 || q.length() > 512 || model.length() > 256
                || q.indexOf(0) >= 0 || model.indexOf(0) >= 0
                || (from != null && to != null && !from.isBefore(to))) throw invalid("分页或筛选条件无效");
        StringBuilder sql = new StringBuilder(SCOPE);
        List<Object> args = new ArrayList<>(List.of(scope.library(), scope.username()));
        if (!q.isBlank()) {
            sql.append(" AND (strpos(lower(question),lower(?))>0 OR strpos(id::text,lower(?))>0)");
            args.add(q.strip());
            args.add(q.strip());
        }
        if (!model.isBlank()) {
            sql.append(" AND strpos(lower(model),lower(?))>0");
            args.add(model.strip());
        }
        if (!status.isEmpty()) {
            if (!Set.of("completed","running","insufficient","failed").contains(status)) throw invalid("运行状态无效");
            sql.append(" AND status=?");
            args.add(status);
        }
        switch (feedback) {
            case "" -> {}
            case "any" -> sql.append(" AND rating IS NOT NULL");
            case "none" -> sql.append(" AND rating IS NULL");
            case "helpful","unhelpful" -> {
                sql.append(" AND rating=?");
                args.add(feedback);
            }
            default -> throw invalid("反馈筛选条件无效");
        }
        if (from != null) {
            sql.append(" AND created_at>=?");
            args.add(from);
        }
        if (to != null) {
            sql.append(" AND created_at<?");
            args.add(to);
        }
        long total = db.queryForObject("SELECT count(*)" + sql, Long.class, args.toArray());
        args.add(size);
        args.add((page - 1L) * size);
        var rows = db.query("""
                SELECT id, question, model, status, created_at, duration_ms, first_token_ms,
                       input_tokens, output_tokens, rating, reason
                """ + sql + " ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?", (r, i) ->
                new Summary(r.getObject("id", UUID.class), r.getString("question"), r.getString("model"),
                        r.getString("status"), r.getObject("created_at", OffsetDateTime.class),
                        r.getObject("duration_ms", Double.class), r.getObject("first_token_ms", Double.class),
                        r.getObject("input_tokens", Integer.class), r.getObject("output_tokens", Integer.class),
                        r.getString("rating"), r.getString("reason")), args.toArray());
        return new Page(rows, total);
    }

    @PutMapping("/{runId}/feedback")
    @Transactional
    public Feedback save(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID runId, @RequestBody Edit edit) {
        work.beforeCommit(scope, LibraryAccess.Role.READER);
        requireAnswer(scope, runId);
        boolean negative = "unhelpful".equals(edit.rating());
        if (!negative && !"helpful".equals(edit.rating())) throw invalid("请选择是否有帮助");
        if (negative && (edit.reason() == null || !REASONS.contains(edit.reason()))) throw invalid("请选择反馈原因");
        String correction = clean(edit.correction(), 4000);
        String note = clean(edit.note(), 2000);
        if (!negative && (edit.reason() != null || !correction.isEmpty() || edit.chunkId() != null))
            throw invalid("只有负面反馈可以附带纠错");
        if (edit.chunkId() != null && !Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM groundedrun.chunk c
                    JOIN groundedrun.document_version v ON v.id=c.version_id
                    JOIN groundedrun.readable_document d ON d.id=v.document_id
                    WHERE c.id=? AND d.library_id=? AND d.withdrawn_at IS NULL)
                """, Boolean.class, edit.chunkId(), scope.library())))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "纠错片段不可用，请重新选择");
        db.update("""
                INSERT INTO groundedrun.chat_feedback (run_id,rating,reason,correction,note,chunk_id)
                VALUES (?,?,?,?,?,?)
                ON CONFLICT (run_id) DO UPDATE SET rating=excluded.rating, reason=excluded.reason,
                    correction=excluded.correction, note=excluded.note, chunk_id=excluded.chunk_id, updated_at=now()
                """, runId, edit.rating(), edit.reason(), correction, note, edit.chunkId());
        return db.queryForObject("SELECT *" + SCOPE + " AND id=?", (r, i) -> feedback(r),
                scope.library(), scope.username(), runId);
    }

    @DeleteMapping("/{runId}/feedback")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void remove(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID runId) {
        work.beforeCommit(scope, LibraryAccess.Role.READER);
        requireAnswer(scope, runId);
        db.update("DELETE FROM groundedrun.chat_feedback WHERE run_id=?", runId);
    }

    private void requireAnswer(LibraryScope scope, UUID runId) {
        String status = db.queryForList("SELECT status" + SCOPE + " AND id=?", String.class,
                        scope.library(), scope.username(), runId).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "运行记录不存在"));
        if (!"completed".equals(status) && !"insufficient".equals(status))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "仅支持对已完成的回答或资料不足的结果反馈");
    }

    private static String clean(String text, int limit) {
        if (text == null) return "";
        if (text.length() > limit || text.indexOf(0) >= 0) throw invalid("反馈内容过长或包含非法字符");
        return text.strip();
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
