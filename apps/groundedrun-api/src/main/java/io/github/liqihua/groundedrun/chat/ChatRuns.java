package io.github.liqihua.groundedrun.chat;

import io.github.liqihua.groundedrun.access.WorkAccess;
import io.github.liqihua.groundedrun.access.LibraryAccess;

import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.experience.ExperienceRecall;
import io.github.liqihua.groundedrun.retrieval.SearchResult.Ranking;
import io.github.liqihua.groundedrun.retrieval.SearchResult.Trace;
import org.springframework.transaction.annotation.Transactional;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Repository
class ChatRuns {
    record Source(
            String documentId,
            String documentName,
            String versionId,
            int versionNumber,
            String chunkId,
            int ordinal,
            String heading,
            Map<?, ?> location) {}
    record Evidence(int number, Source source, double score, String text, String excerpt, Ranking ranking) {}
    record Run(UUID runId, UUID threadId, String question, String model, String status, String answer,
               List<Evidence> citations, OffsetDateTime createdAt, RunCenter.Feedback feedback) {}
    record ThreadInfo(UUID threadId, String title, OffsetDateTime updatedAt) {}
    record Step(int step, String query, List<Evidence> hits, OffsetDateTime finishedAt, Trace trace) {}
    record Metrics(OffsetDateTime finishedAt, String promptVersion, String searchMode, Boolean rewriteEnabled,
                   Double firstTokenMs, Double durationMs, Integer inputTokens, Integer outputTokens) {}
    record Detail(Run run, List<Step> searches, QueryRewriter.Plan rewrite, Metrics metrics, List<RunTrace.Span> spans, boolean evaluation,
                  List<ExperienceRecall.Hit> experiences, FollowUp.Intent intent) {}
    record Turn(String question, String answer) {}

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final String model;
    private final ExperienceRecall recall;
    private final WorkAccess work;

    ChatRuns(WorkAccess work, JdbcTemplate db, ObjectMapper json, ExperienceRecall recall, @Value("${spring.ai.ollama.chat.model}") String model) {
        this.work = work;
        this.db = db;
        this.json = json;
        this.model = model;
        this.recall = recall;
    }

    @Transactional
    public UUID start(UUID thread, String question, LibraryScope scope, String mode, boolean rewrite, boolean evaluation) {
        work.fence(scope, LibraryAccess.Role.READER);
        db.update("INSERT INTO groundedrun.chat_thread(id,library_id,username,evaluation) VALUES (?,?,?,?) ON CONFLICT DO NOTHING",
                thread, scope.library(), scope.username(), evaluation);
        requireThread(thread,scope,evaluation);
        UUID id = UUID.randomUUID();
        try {
            db.update("""
                INSERT INTO groundedrun.chat_run(id,thread_id,question,model,prompt_version,search_mode,rewrite_enabled)
                VALUES (?,?,?,?,?,?,?)
                """, id, thread, question, model, RunTrace.PROMPT_VERSION, mode, rewrite);
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "这个会话已有正在生成的回答");
        }
        return id;
    }

    @Scheduled(fixedDelay = 60000)
    void expireInterrupted() {
        db.update("""
            UPDATE groundedrun.chat_run SET status='failed', answer='运行中断，请重新提问。', finished_at=now(),
                duration_ms=extract(epoch from (now()-created_at))*1000
            WHERE status='running' AND created_at < now() - interval '5 minutes'
            """);
    }

    void markGuideReview(UUID id) {
        db.update("UPDATE groundedrun.chat_run SET prompt_version='qa-19.5-guide-v9' WHERE id=? AND status='running'", id);
    }

    @Transactional
    public void savePlan(LibraryScope scope, UUID id, QueryRewriter.Plan plan, FollowUp focus) {
        work.fence(scope, LibraryAccess.Role.READER);
        db.update("""
            UPDATE groundedrun.chat_run SET rewrite=?::jsonb, prompt_version=coalesce(?,prompt_version)
            WHERE id=? AND status='running'
            """, plan == null ? null : json.writeValueAsString(plan), focus != null && focus.structured() ? "qa-11.4-context-v1" : null, id);
    }

    @Transactional
    public void beginSearch(LibraryScope scope, UUID id, int step, String query) {
        work.fence(scope, LibraryAccess.Role.READER);
        db.update("INSERT INTO groundedrun.chat_search(run_id,step,query) VALUES (?,?,?)", id, step, query);
    }

    @Transactional
    public void endSearch(LibraryScope scope, UUID id, int step, List<Evidence> hits, Trace trace) {
        work.fence(scope, LibraryAccess.Role.READER);
        db.update("""
            UPDATE groundedrun.chat_search SET hits=?::jsonb, trace=?::jsonb, finished_at=coalesce(finished_at, now())
            WHERE run_id=? AND step=?
            """, json.writeValueAsString(hits), json.writeValueAsString(trace), id, step);
    }

    @Transactional
    public boolean finish(LibraryScope scope, UUID id, String status, String answer, List<Evidence> citations, RunTrace trace) {
        if (!"failed".equals(status)) {
            work.fence(scope, LibraryAccess.Role.READER);
            requireVisible(id);
        }
        var spans = trace.snapshot();
        if ("failed".equals(status)) {
            // Retain observed costs and timings, not input arguments or generated summaries.
            spans = spans.stream().map(s -> new RunTrace.Span(s.sequence(), s.stage(), s.startMs(), s.durationMs(),
                    s.status(), "", s.step(), null, s.inputTokens(), s.outputTokens())).toList();
        }
        int count = db.update("""
            UPDATE groundedrun.chat_run SET status=?, answer=?, citations=?::jsonb, finished_at=now(),
                first_token_ms=?, duration_ms=?, input_tokens=?, output_tokens=?
            WHERE id=? AND status='running'
            """, status, answer, json.writeValueAsString(citations), trace.firstTokenMs(), trace.elapsed(),
                total(spans, RunTrace.Span::inputTokens), total(spans, RunTrace.Span::outputTokens), id);
        if (count == 0) return false;
        if (!spans.isEmpty()) db.batchUpdate("""
                INSERT INTO groundedrun.run_span
                    (run_id,sequence,stage,start_ms,duration_ms,status,summary,step,argument,input_tokens,output_tokens)
                VALUES (?,?,?,?,?,?,?,?,?,?,?)
                """, spans.stream().map(s -> new Object[]{id, s.sequence(), s.stage(), s.startMs(), s.durationMs(),
                        s.status(), s.summary(), s.step(), s.argument(), s.inputTokens(), s.outputTokens()}).toList());
        return true;
    }

    private static Integer total(List<RunTrace.Span> spans, Function<RunTrace.Span,Integer> get) {
        return spans.stream().map(get).filter(java.util.Objects::nonNull).reduce(Integer::sum).orElse(null);
    }

    private void requireThread(UUID thread, LibraryScope scope, boolean evaluation) {
        if (!Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM groundedrun.chat_thread WHERE id=? AND library_id=? AND username=? AND evaluation=?)
            """, Boolean.class,thread,scope.library(),scope.username(),evaluation)))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"会话不存在");
    }

    List<ThreadInfo> threads(LibraryScope scope) {
        return db.query("""
            SELECT thread_id, title, updated_at FROM (
              SELECT DISTINCT ON (thread_id) thread_id, question AS title,
                     max(created_at) OVER (PARTITION BY thread_id) AS updated_at
              FROM groundedrun.readable_chat_run r JOIN groundedrun.chat_thread t ON t.id=r.thread_id
              WHERE NOT t.evaluation AND t.library_id=? AND t.username=? ORDER BY thread_id, created_at, r.id
            ) first_turns ORDER BY updated_at DESC
            """, DataClassRowMapper.newInstance(ThreadInfo.class), scope.library(), scope.username());
    }

    void requireVisible(UUID runId) {
        if (!Boolean.TRUE.equals(db.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM groundedrun.readable_chat_run WHERE id=?)",
                Boolean.class, runId))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "知识源访问权限已变更");
        }
    }

    List<Turn> history(UUID thread) {
        var turns = db.query("""
            SELECT question, left(answer, 800) AS answer FROM groundedrun.readable_chat_run
            WHERE thread_id=? AND status IN ('completed','insufficient')
            AND NOT EXISTS (
              SELECT 1 FROM groundedrun.chat_search s CROSS JOIN LATERAL jsonb_array_elements(s.hits) h
              JOIN groundedrun.document d ON d.id=(h->'source'->>'documentId')::uuid
              WHERE s.run_id=readable_chat_run.id AND d.withdrawn_at IS NOT NULL
            ) AND NOT EXISTS (
              SELECT 1 FROM groundedrun.experience_run_document x JOIN groundedrun.document d ON d.id=x.document_id
              WHERE x.run_id=readable_chat_run.id AND d.withdrawn_at IS NOT NULL
            ) ORDER BY created_at DESC LIMIT 4
            """, DataClassRowMapper.newInstance(Turn.class), thread);
        return turns.reversed();
    }

    List<Run> thread(UUID thread, LibraryScope scope) {
        requireThread(thread,scope,false);
        return db.query("SELECT * FROM groundedrun.personal_run WHERE thread_id=? ORDER BY created_at,id", this::runRow, thread);
    }

    Detail detail(UUID id, LibraryScope scope) {
        return detail(id, scope, false);
    }

    Detail detail(UUID id, LibraryScope scope, boolean worker) {
        record Header(Run run, QueryRewriter.Plan rewrite, Metrics metrics, boolean evaluation) {}
        var detail = db.query("""
                SELECT r.*, t.evaluation FROM groundedrun.run_record r
                JOIN groundedrun.chat_thread t ON t.id=r.thread_id
                WHERE r.id=? AND r.library_id=? AND r.username=?
                  AND (NOT t.evaluation OR ? OR EXISTS (
                      SELECT 1 FROM groundedrun.visible_result e WHERE e.run_id=r.id))
                """, (rs, i) -> {
            var metrics = new Metrics(rs.getObject("finished_at", OffsetDateTime.class), rs.getString("prompt_version"),
                    rs.getString("search_mode"), rs.getObject("rewrite_enabled", Boolean.class),
                    rs.getObject("first_token_ms", Double.class), rs.getObject("duration_ms", Double.class),
                    rs.getObject("input_tokens", Integer.class), rs.getObject("output_tokens", Integer.class));
            String plan = rs.getString("rewrite");
            return new Header(runRow(rs, i), plan == null ? null : json.readValue(plan, QueryRewriter.Plan.class), metrics, rs.getBoolean("evaluation"));
        }, id, scope.library(), scope.username(), worker).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "运行记录不存在"));
        // The top five are protected by readable_chat_run. Never expose identifiers of
        // lower-ranked candidates after their source becomes inaccessible.
        var steps = db.query("""
            SELECT s.step,s.query,s.hits,s.finished_at,
              CASE WHEN EXISTS (
                SELECT 1 FROM jsonb_array_elements(s.trace->'recall'->'candidates') x
                LEFT JOIN groundedrun.chunk c ON c.id=(x->>'chunkId')::uuid
                LEFT JOIN groundedrun.document_version v ON v.id=c.version_id
                LEFT JOIN groundedrun.readable_document d ON d.id=v.document_id AND d.library_id=?
                WHERE d.id IS NULL
              ) THEN s.trace - 'recall' ELSE s.trace END AS trace
            FROM groundedrun.chat_search s WHERE run_id=? ORDER BY s.step
            """,
            (rs, i) -> new Step(rs.getInt("step"), rs.getString("query"), evidence(rs.getString("hits")),
                rs.getObject("finished_at", OffsetDateTime.class),
                rs.getString("trace") == null ? null : json.readValue(rs.getString("trace"), Trace.class)), scope.library(), id);
        var spans = db.query("SELECT * FROM groundedrun.run_span WHERE run_id=? ORDER BY sequence",
                DataClassRowMapper.newInstance(RunTrace.Span.class), id);
        return new Detail(detail.run(), steps, detail.rewrite(), detail.metrics(), spans, detail.evaluation(),
                spans.stream().anyMatch(s -> s.stage().equals("experience")) ? recall.history(scope, id) : List.of(),
                spans.stream().filter(s -> "context".equals(s.stage()) && s.argument() != null)
                        .map(s -> json.readValue(s.argument(), FollowUp.Intent.class)).findFirst().orElse(null));
    }

    private Run runRow(java.sql.ResultSet rs, int index) throws java.sql.SQLException {
        return new Run(rs.getObject("id", UUID.class), rs.getObject("thread_id", UUID.class), rs.getString("question"),
            rs.getString("model"), rs.getString("status"), rs.getString("answer"), evidence(rs.getString("citations")),
            rs.getObject("created_at", OffsetDateTime.class), RunCenter.feedback(rs));
    }

    private List<Evidence> evidence(String value) {
        return json.readValue(value, new TypeReference<List<Evidence>>() {});
    }
}
