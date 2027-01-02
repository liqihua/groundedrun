package io.github.liqihua.groundedrun.experience;

import io.github.liqihua.groundedrun.access.WorkAccess;
import io.github.liqihua.groundedrun.access.LibraryAccess;
import io.github.liqihua.groundedrun.access.LibraryScope;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.*;

@Repository
class ExperienceStore {
    static final Set<String> CATEGORIES = Set.of("rewrite", "retrieval", "verification", "refusal");
    static final Set<String> KINDS = Set.of("helpful", "correction", "supplement", "evaluation");
    private static final Set<String> STATES = Set.of("pending", "enabled", "disabled");
    private static final int PAGE_SIZE = 20;

    record Content(String name, String category, String scenario, String guidance) {
        Content checked() {
            if (category == null || !CATEGORIES.contains(category)) throw bad("请选择经验分类");
            return new Content(text(name, 80, "经验名称"), category,
                    text(scenario, 500, "适用场景"), text(guidance, 1500, "推荐做法"));
        }
    }
    record Reference(String kind, UUID runId, UUID comparedId, OffsetDateTime occurredAt) {}
    record Source(Reference ref, String question, List<String> queries, String reason, String correction,
                  UUID chunkId, String heading, String strategy, String comparedStrategy) {}
    record Revision(int version, Content content, String state, String action, String actor,
                    String note, OffsetDateTime createdAt, OffsetDateTime expiresAt) {}
    record Entry(UUID id, Source source, String model, Revision current, String backend,
                 String indexState, long useCount, OffsetDateTime lastUsedAt) {}
    record Page<T>(List<T> items, long total) {}
    record Decision(Integer version, String action, String note, Integer restoreVersion, OffsetDateTime expiresAt) {}

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final LibraryAccess access;
    private final WorkAccess work;

    ExperienceStore(WorkAccess work, JdbcTemplate db, ObjectMapper json, LibraryAccess access) {
        this.work = work;
        this.db = db;
        this.json = json;
        this.access = access;
    }

    static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "经验或来源不存在，或已不可访问");
    }

    private static ResponseStatusException conflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "记录已变化或来源已提取，请刷新后重试");
    }

    private static String text(String value, int max, String field) {
        if (value == null || value.isBlank() || value.indexOf(0) >= 0 || value.length() > max)
            throw bad(field + "不能为空，最多 " + max + " 个字符");
        return value.strip();
    }

    private static int offset(int page) {
        if (page < 1 || page > 1000000) throw bad("页码无效");
        return (page - 1) * PAGE_SIZE;
    }

    private static final String SOURCE = """
            SELECT s.*, (SELECT jsonb_agg(query ORDER BY step) FROM groundedrun.chat_search
                          WHERE run_id=s.run_id) AS queries
            """;
    private static final String SOURCE_SCOPE = """
            FROM groundedrun.experience_source s WHERE s.library_id=? AND s.username=?
              AND NOT EXISTS (
                SELECT 1 FROM groundedrun.evaluation_result r
                JOIN groundedrun.evaluation_job j ON j.id=r.job_id
                WHERE r.run_id=s.run_id AND j.experience_threshold IS NOT NULL
              )
            """;

    private Source source(ResultSet rs, int row) throws SQLException {
        var ref = new Reference(rs.getString("kind"), rs.getObject("run_id", UUID.class),
                rs.getObject("compared_id", UUID.class), rs.getObject("occurred_at", OffsetDateTime.class));
        String queries = rs.getString("queries");
        return new Source(ref, rs.getString("question"),
                queries == null ? List.of() : List.of(json.readValue(queries, String[].class)),
                rs.getString("reason"), rs.getString("correction"), rs.getObject("chunk_id", UUID.class),
                rs.getString("heading"), rs.getString("strategy"), rs.getString("compared_strategy"));
    }

    Page<Source> sources(LibraryScope scope, String kind, UUID run, int page) {
        if (!kind.isEmpty() && !KINDS.contains(kind)) throw bad("来源类型无效");
        String filter = SOURCE_SCOPE + """
                AND (?='' OR s.kind=?) AND (?::uuid IS NULL OR s.run_id=?)
                AND NOT EXISTS (SELECT 1 FROM groundedrun.experience e
                                WHERE e.run_id=s.run_id AND e.kind=s.kind AND e.deleted_at IS NULL)
                """;
        Object[] args = {scope.library(), scope.username(), kind, kind, run, run};
        long total = db.queryForObject("SELECT count(*) " + filter, Long.class, args);
        var items = db.query(SOURCE + filter +
                " ORDER BY s.occurred_at DESC,s.run_id,s.kind LIMIT 20 OFFSET " + offset(page), this::source, args);
        return new Page<>(items, total);
    }

    Source resolve(LibraryScope scope, Reference ref) {
        if (ref == null || ref.runId() == null || ref.kind() == null || !KINDS.contains(ref.kind())
                || ref.occurredAt() == null) throw bad("请选择有效来源");
        var source = db.query(SOURCE + SOURCE_SCOPE + " AND s.run_id=? AND s.kind=?", this::source,
                scope.library(), scope.username(), ref.runId(), ref.kind()).stream().findFirst()
                .orElseThrow(ExperienceStore::missing);
        if (!source.ref().occurredAt().isEqual(ref.occurredAt())
                || !Objects.equals(source.ref().comparedId(), ref.comparedId())) throw conflict();
        if (Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM groundedrun.experience
                              WHERE run_id=? AND kind=? AND deleted_at IS NULL)
                """, Boolean.class, ref.runId(), ref.kind()))) throw conflict();
        return source;
    }

    private static final String DETAILS = """
            SELECT e.*,r.*, (SELECT active_backend FROM groundedrun.vector_settings) AS backend,
              CASE WHEN r.state<>'enabled' THEN 'inactive'
                   WHEN r.expires_at<=now() THEN 'expired'
                   WHEN NOT EXISTS(SELECT 1 FROM groundedrun.recallable_experience x WHERE x.id=e.id) THEN 'blocked'
                   ELSE coalesce((SELECT i.state FROM groundedrun.experience_index i
                       WHERE i.experience_id=e.id AND i.version=e.version
                         AND i.backend=(SELECT active_backend FROM groundedrun.vector_settings)), 'pending') END AS index_state,
              (SELECT count(*) FROM groundedrun.experience_use u
               JOIN groundedrun.personal_run p ON p.id=u.run_id WHERE u.experience_id=e.id) AS uses,
              (SELECT max(u.created_at) FROM groundedrun.experience_use u
               JOIN groundedrun.personal_run p ON p.id=u.run_id WHERE u.experience_id=e.id) AS last_used_at
            """;

    @Transactional
    public void retry(LibraryScope scope, UUID id, int version) {
        work.fence(scope, LibraryAccess.Role.READER);
        Entry item = get(scope, id);
        if (item.current().version() != version || !"failed".equals(item.indexState()) || db.update("""
                UPDATE groundedrun.experience_index SET state='pending',retry_at=now(),work_scope=?::jsonb
                WHERE experience_id=? AND version=? AND backend=? AND state='failed'
                """, work.encode(scope), id, version, item.backend()) != 1) throw conflict();
    }

    private static final String ENTRIES = """
            FROM groundedrun.visible_experience e JOIN groundedrun.experience_revision r
              ON r.experience_id=e.id AND r.version=e.version
            WHERE e.library_id=? AND e.username=?
            """;

    private Revision revision(ResultSet rs, int row) throws SQLException {
        return new Revision(rs.getInt("version"), json.readValue(rs.getString("content"), Content.class),
                rs.getString("state"), rs.getString("action"), rs.getString("actor"), rs.getString("note"),
                rs.getObject("created_at", OffsetDateTime.class), rs.getObject("expires_at", OffsetDateTime.class));
    }

    private Entry entry(ResultSet rs, int row) throws SQLException {
        String origin = rs.getString("origin");
        return new Entry(rs.getObject("id", UUID.class), origin == null ? null : json.readValue(origin, Source.class),
                rs.getString("model"), revision(rs, row), rs.getString("backend"), rs.getString("index_state"),
                rs.getLong("uses"), rs.getObject("last_used_at", OffsetDateTime.class));
    }

    Page<Entry> list(LibraryScope scope, String q, String state, String category, int page) {
        if (!state.isEmpty() && !STATES.contains(state)) throw bad("状态无效");
        if (!category.isEmpty() && !CATEGORIES.contains(category)) throw bad("分类无效");
        if (q.length() > 100 || q.indexOf(0) >= 0) throw bad("搜索词过长或包含非法字符");
        String filter = ENTRIES + """
                AND (?='' OR r.state=?) AND (?='' OR r.content->>'category'=?)
                AND strpos(lower(concat_ws(' ',r.content->>'name',r.content->>'scenario',r.content->>'guidance')),
                           lower(?))>0
                """;
        Object[] args = {scope.library(), scope.username(), state, state, category, category, q.strip()};
        long total = db.queryForObject("SELECT count(*) " + filter, Long.class, args);
        var items = db.query(DETAILS + filter +
                " ORDER BY r.created_at DESC,e.id LIMIT 20 OFFSET " + offset(page), this::entry, args);
        return new Page<>(items, total);
    }

    Entry get(LibraryScope scope, UUID id) {
        return db.query(DETAILS + ENTRIES + " AND e.id=?", this::entry,
                scope.library(), scope.username(), id).stream().findFirst().orElseThrow(ExperienceStore::missing);
    }

    List<Revision> history(LibraryScope scope, UUID id) {
        var rows = db.query("""
                SELECT r.* FROM groundedrun.visible_experience e
                JOIN groundedrun.experience_revision r ON r.experience_id=e.id
                WHERE e.library_id=? AND e.username=? AND e.id=? ORDER BY r.version DESC
                """, this::revision, scope.library(), scope.username(), id);
        if (rows.isEmpty()) throw missing();
        return rows;
    }

    @Transactional
    public Entry create(LibraryScope scope, Content content, Reference ref, String model) {
        work.beforeCommit(scope, LibraryAccess.Role.READER);
        if (content == null) throw bad("请填写经验");
        // Resolve a second time after inference. No database transaction spans a model call.
        access.require(scope, LibraryAccess.Role.READER);
        Source source = ref == null ? null : resolve(scope, ref);
        UUID id = UUID.randomUUID();
        try {
            db.update("""
                    INSERT INTO groundedrun.experience(id,library_id,username,kind,run_id,compared_id,origin_chunk,origin,model)
                    VALUES (?,?,?,?,?,?,?,?::jsonb,?)
                    """, id, scope.library(), scope.username(), ref == null ? "manual" : ref.kind(),
                    ref == null ? null : ref.runId(), ref == null ? null : ref.comparedId(),
                    source == null ? null : source.chunkId(), source == null ? null : json.writeValueAsString(source), model);
        } catch (DuplicateKeyException duplicate) {
            throw conflict();
        }
        return append(scope, id, 1, content.checked(), "pending", "create", "", null);
    }

    private Entry append(LibraryScope scope, UUID id, int version, Content content, String state, String action,
                         String note, OffsetDateTime expiresAt) {
        db.update("""
                INSERT INTO groundedrun.experience_revision(experience_id,version,content,state,action,actor,note,expires_at)
                VALUES (?,?,?::jsonb,?,?,?,?,?)
                """, id, version, json.writeValueAsString(content), state, action, scope.username(), note, expiresAt);
        return get(scope, id);
    }

    private Revision advance(LibraryScope scope, UUID id, Integer version, boolean delete) {
        if (version == null || version < 1) throw bad("请提供当前版本号");
        var current = get(scope, id).current();
        if (current.version() != version || db.update("""
                UPDATE groundedrun.experience SET version=version+1, deleted_at=CASE WHEN ? THEN now() END
                WHERE id=? AND library_id=? AND username=? AND version=? AND deleted_at IS NULL
                """, delete, id, scope.library(), scope.username(), version) != 1) throw conflict();
        return current;
    }

    @Transactional
    public void remove(LibraryScope scope, UUID id, int version) {
        work.beforeCommit(scope, LibraryAccess.Role.READER);
        advance(scope, id, version, true);
    }

    @Transactional
    public Entry edit(LibraryScope scope, UUID id, Integer version, Content content) {
        work.beforeCommit(scope, LibraryAccess.Role.READER);
        if (content == null) throw bad("请填写经验");
        advance(scope, id, version, false);
        return append(scope, id, version+1, content.checked(), "pending", "edit", "", null);
    }

    @Transactional
    public Entry decide(LibraryScope scope, UUID id, Decision decision) {
        work.beforeCommit(scope, LibraryAccess.Role.READER);
        var current = advance(scope, id, decision.version(), false);
        Content content = current.content();
        String action = Objects.toString(decision.action(), "");
        String note = Objects.toString(decision.note(), "").strip();
        if (note.length() > 500 || note.indexOf(0) >= 0) throw bad("审核说明最多 500 个字符");
        String state = switch (action) {
            case "approve" -> current.state().equals("pending") ? "enabled" : null;
            case "disable" -> current.state().equals("disabled") ? null : "disabled";
            case "submit" -> current.state().equals("disabled") ? "pending" : null;
            case "restore" -> {
                Integer old = decision.restoreVersion();
                if (old == null || old < 1 || old >= current.version()) throw bad("请选择历史版本");
                content = db.query("""
                        SELECT * FROM groundedrun.experience_revision WHERE experience_id=? AND version=?
                        """, this::revision, id, old).stream().findFirst().orElseThrow(ExperienceStore::missing).content();
                note = "恢复自 v" + old;
                yield "pending";
            }
            default -> throw bad("操作类型无效");
        };
        if (state == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "当前状态不允许此操作");
        if (decision.expiresAt() != null && (!action.equals("approve") || !decision.expiresAt().isAfter(OffsetDateTime.now())))
            throw bad("只能在启用时指定未来的过期时间");
        return append(scope, id, current.version()+1, content, state, action, note, decision.expiresAt());
    }
}
