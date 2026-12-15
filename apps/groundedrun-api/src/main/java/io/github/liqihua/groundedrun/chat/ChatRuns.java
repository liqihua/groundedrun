package io.github.liqihua.groundedrun.chat;

import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.retrieval.SearchResult.Ranking;
import io.github.liqihua.groundedrun.retrieval.SearchResult.Trace;
import org.springframework.transaction.annotation.Transactional;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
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
               List<Evidence> citations, OffsetDateTime createdAt) {}
    record ThreadInfo(UUID threadId, String title, OffsetDateTime updatedAt) {}
    record Step(int step, String query, List<Evidence> hits, OffsetDateTime finishedAt, Trace trace) {}
    record Detail(Run run, List<Step> searches, QueryRewriter.Plan rewrite) {}
    record Turn(String question, String answer) {}

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final String model;

    ChatRuns(JdbcTemplate db, ObjectMapper json, @Value("${spring.ai.ollama.chat.model}") String model) {
        this.db = db;
        this.json = json;
        this.model = model;
    }

    @Transactional
    public UUID start(UUID thread, String question, LibraryScope scope) {
        db.update("INSERT INTO groundedrun.chat_thread VALUES (?,?,?) ON CONFLICT DO NOTHING", thread, scope.library(), scope.username());
        requireThread(thread,scope);
        UUID id = UUID.randomUUID();
        try {
            db.update("INSERT INTO groundedrun.chat_run(id,thread_id,question,model) VALUES (?,?,?,?)", id, thread, question, model);
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "这个会话已有正在生成的回答");
        }
        return id;
    }

    @Scheduled(fixedDelay = 60000)
    void expireInterrupted() {
        db.update("""
            UPDATE groundedrun.chat_run SET status='failed', answer='运行中断，请重新提问。', finished_at=now()
            WHERE status='running' AND created_at < now() - interval '5 minutes'
            """);
    }

    void saveRewrite(UUID id, QueryRewriter.Plan plan) {
        db.update("UPDATE groundedrun.chat_run SET rewrite=?::jsonb WHERE id=? AND status='running'",
                json.writeValueAsString(plan), id);
    }

    void beginSearch(UUID id, int step, String query) {
        db.update("INSERT INTO groundedrun.chat_search(run_id,step,query) VALUES (?,?,?)", id, step, query);
    }

    void endSearch(UUID id, int step, List<Evidence> hits, Trace trace) {
        db.update("""
            UPDATE groundedrun.chat_search SET hits=?::jsonb, trace=?::jsonb, finished_at=coalesce(finished_at, now())
            WHERE run_id=? AND step=?
            """, json.writeValueAsString(hits), json.writeValueAsString(trace), id, step);
    }

    boolean finish(UUID id, String status, String answer, List<Evidence> citations) {
        return db.update("""
            UPDATE groundedrun.chat_run SET status=?, answer=?, citations=?::jsonb, finished_at=now()
            WHERE id=? AND status='running'
            """, status, answer, json.writeValueAsString(citations), id) == 1;
    }

    private void requireThread(UUID thread, LibraryScope scope) {
        if (!Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM groundedrun.chat_thread WHERE id=? AND library_id=? AND username=?)
            """, Boolean.class,thread,scope.library(),scope.username())))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"会话不存在");
    }

    List<ThreadInfo> threads(LibraryScope scope) {
        return db.query("""
            SELECT thread_id, title, updated_at FROM (
              SELECT DISTINCT ON (thread_id) thread_id, question AS title,
                     max(created_at) OVER (PARTITION BY thread_id) AS updated_at
              FROM groundedrun.readable_chat_run r JOIN groundedrun.chat_thread t ON t.id=r.thread_id
              WHERE t.library_id=? AND t.username=? ORDER BY thread_id, created_at, r.id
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
            ) ORDER BY created_at DESC LIMIT 4
            """, DataClassRowMapper.newInstance(Turn.class), thread);
        return turns.reversed();
    }

    List<Run> thread(UUID thread, LibraryScope scope) {
        requireThread(thread,scope);
        return db.query("SELECT * FROM groundedrun.readable_chat_run WHERE thread_id=? ORDER BY created_at,id", this::runRow, thread);
    }

    Detail detail(UUID id, LibraryScope scope) {
        Run run = db.query("SELECT r.* FROM groundedrun.readable_chat_run r JOIN groundedrun.chat_thread t ON t.id=r.thread_id WHERE r.id=? AND t.library_id=? AND t.username=?", this::runRow, id,scope.library(),scope.username()).stream()
            .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "运行记录不存在"));
        var steps = db.query("SELECT * FROM groundedrun.chat_search WHERE run_id=? ORDER BY step",
            (rs, i) -> new Step(rs.getInt("step"), rs.getString("query"), evidence(rs.getString("hits")),
                rs.getObject("finished_at", OffsetDateTime.class),
                rs.getString("trace") == null ? null : json.readValue(rs.getString("trace"), Trace.class)), id);
        // The visibility view predates the nullable rewrite field. Scope was checked above.
        String plan = db.queryForObject("SELECT rewrite FROM groundedrun.chat_run WHERE id=?", String.class, run.runId());
        return new Detail(run, steps, plan == null ? null : json.readValue(plan, QueryRewriter.Plan.class));
    }

    private Run runRow(java.sql.ResultSet rs, int index) throws java.sql.SQLException {
        return new Run(rs.getObject("id", UUID.class), rs.getObject("thread_id", UUID.class), rs.getString("question"),
            rs.getString("model"), rs.getString("status"), rs.getString("answer"), evidence(rs.getString("citations")),
            rs.getObject("created_at", OffsetDateTime.class));
    }

    private List<Evidence> evidence(String value) {
        return json.readValue(value, new TypeReference<List<Evidence>>() {});
    }
}
