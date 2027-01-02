package io.github.liqihua.groundedrun.sources;

import io.github.liqihua.groundedrun.access.WorkAccess;
import io.github.liqihua.groundedrun.access.LibraryAccess;
import io.github.liqihua.groundedrun.access.LibraryScope;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class SourceManager {
    record Form(
            String kind,
            String name,
            String repository,
            String path,
            Boolean enabled,
            Integer intervalMinutes,
            String token,
            Boolean clearToken) {
        Form {
            if (enabled == null) enabled = true;
            if (clearToken == null) clearToken = false;
            if (intervalMinutes == null) intervalMinutes = 0;
        }

        @Override
        public String toString() {
            return kind;
        }
    }

    record Source(
            UUID id,
            UUID libraryId,
            String kind,
            String name,
            String repository,
            String path,
            boolean enabled,
            int intervalMinutes,
            byte[] encryptedToken) {}

    record Summary(
            UUID id,
            String kind,
            String name,
            String repository,
            String path,
            boolean enabled,
            int intervalMinutes,
            boolean hasToken,
            OffsetDateTime nextRunAt,
            String status,
            OffsetDateTime lastRunAt,
            int documents) {}

    record Run(
            UUID id,
            String triggerType,
            String requestedBy,
            String status,
            OffsetDateTime createdAt,
            OffsetDateTime finishedAt,
            int added,
            int updated,
            int skipped,
            int hidden,
            int failures,
            String error) {}

    private final JdbcTemplate db;
    private final LibraryAccess access;
    private final SourceSecrets secrets;
    private final Map<String, KnowledgeSourceConnector> connectors;
    private final WorkAccess work;

    SourceManager(WorkAccess work,
            JdbcTemplate db,
            LibraryAccess access,
            SourceSecrets secrets,
            List<KnowledgeSourceConnector> connectors) {
        this.work = work;
        this.db = db;
        this.access = access;
        this.secrets = secrets;
        this.connectors =
                connectors.stream()
                        .collect(
                                Collectors.toMap(
                                        KnowledgeSourceConnector::kind, Function.identity()));
    }

    List<Summary> list(LibraryScope scope) {
        access.require(scope, LibraryAccess.Role.OWNER);
        return db.query(
                """
                SELECT s.id,s.name,s.kind,s.repository,s.path,s.enabled,s.interval_minutes,
                       s.encrypted_token IS NOT NULL AS has_token,s.next_run_at,r.status,r.created_at AS last_run_at,
                       (SELECT count(*) FROM groundedrun.readable_document d WHERE d.source_ref=s.id AND d.withdrawn_at IS NULL) AS documents
                FROM groundedrun.knowledge_source s LEFT JOIN LATERAL (
                    SELECT status,created_at FROM groundedrun.source_run WHERE source_ref=s.id ORDER BY created_at DESC LIMIT 1
                ) r ON true WHERE s.library_id=? ORDER BY s.name,s.id
                """,
                DataClassRowMapper.newInstance(Summary.class),
                scope.library());
    }

    Source get(UUID library, UUID id, boolean lock) {
        return db
                .query(
                        "SELECT * FROM groundedrun.knowledge_source WHERE library_id=? AND id=?"
                                + (lock ? " FOR UPDATE" : ""),
                        DataClassRowMapper.newInstance(Source.class),
                        library,
                        id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到知识源"));
    }

    List<Run> runs(LibraryScope scope, UUID id) {
        access.require(scope, LibraryAccess.Role.OWNER);
        get(scope.library(), id, false);
        return db.query(
                "SELECT * FROM groundedrun.source_run WHERE source_ref=? ORDER BY created_at DESC"
                        + " LIMIT 50",
                DataClassRowMapper.newInstance(Run.class),
                id);
    }

    /** A diagnostic projection. Never forward credentials, remote paths, identities or raw errors. */
    public record SyncStatus(String name, String kind, boolean enabled, String status, OffsetDateTime lastRunAt,
                             int documents, int added, int updated, int skipped, int hidden, int failures) {}

    public List<SyncStatus> syncStatus(LibraryScope scope, String keyword) {
        access.require(scope, LibraryAccess.Role.OWNER);
        return db.query("""
                SELECT s.name, s.kind, s.enabled, coalesce(r.status,'never') AS status, r.created_at AS last_run_at,
                       (SELECT count(*) FROM groundedrun.readable_document d
                        WHERE d.source_ref=s.id AND d.withdrawn_at IS NULL) AS documents,
                       coalesce(r.added,0) AS added, coalesce(r.updated,0) AS updated, coalesce(r.skipped,0) AS skipped,
                       coalesce(r.hidden,0) AS hidden, coalesce(r.failures,0) AS failures
                FROM groundedrun.knowledge_source s LEFT JOIN LATERAL (
                    SELECT * FROM groundedrun.source_run WHERE source_ref=s.id ORDER BY created_at DESC LIMIT 1
                ) r ON true WHERE s.library_id=? AND (s.id::text=? OR position(lower(?) in lower(s.name))>0)
                ORDER BY (lower(s.name)=lower(?)) DESC,s.name,s.id LIMIT 10
                """, DataClassRowMapper.newInstance(SyncStatus.class), scope.library(), keyword, keyword, keyword);
    }

    private static String clean(String value) {
        return value == null ? "" : value.strip();
    }

    private Source validate(LibraryScope scope, UUID id, Form form, boolean lock) {
        access.require(scope, LibraryAccess.Role.OWNER);
        Source old = id == null ? null : get(scope.library(), id, lock);
        if (old == null) id = UUID.randomUUID();
        String kind = clean(form.kind());
        String repo = clean(form.repository());
        String path = clean(form.path()).replaceFirst("/+$", "");
        String name = clean(form.name());
        String token = clean(form.token());
        if (!connectors.containsKey(kind)) throw invalid("请选择 GitHub 或语雀");
        if (name.isEmpty() || name.length() > 100) throw invalid("名称须为 1 至 100 个字符");
        if (kind.equals("github")) repo = repo.toLowerCase(java.util.Locale.ROOT);
        boolean numericBook = kind.equals("yuque") && repo.matches("[0-9]{1,20}");
        if ((!numericBook
                        && !repo.matches("[a-zA-Z0-9_-][a-zA-Z0-9_.-]{0,99}/[a-zA-Z0-9_.-]{1,120}"))
                || repo.endsWith("/.")
                || repo.endsWith("/..")) throw invalid("仓库格式应为 owner/repo 或用户/知识库标识");
        if (old != null && (!old.kind().equals(kind) || !old.repository().equals(repo)))
            throw invalid("切换仓库或类型请新建知识源");
        if (path.length() > 512
                || path.startsWith("/")
                || path.contains("//")
                || path.contains("\\")
                || path.chars().anyMatch(Character::isISOControl)
                || java.util.Arrays.stream(path.split("/"))
                        .anyMatch(part -> part.equals(".") || part.equals(".."))
                || (kind.equals("yuque") && !path.isEmpty())) throw invalid("请输入有效的仓库相对路径");
        if (form.intervalMinutes() < 0 || form.intervalMinutes() > 10080)
            throw invalid("同步间隔须为 0 至 10080 分钟");
        if (!token.isEmpty() && (!token.matches("[!-~]{1,4096}") || form.clearToken()))
            throw invalid("访问令牌格式无效");
        byte[] encrypted = old == null || form.clearToken() ? null : old.encryptedToken();
        if (!token.isEmpty()) encrypted = secrets.seal(id, token);
        if (kind.equals("yuque") && encrypted == null) throw invalid("语雀需要访问令牌");
        return new Source(
                id,
                scope.library(),
                kind,
                name,
                repo,
                path,
                form.enabled(),
                form.intervalMinutes(),
                encrypted);
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    KnowledgeSourceConnector connector(Source source) {
        return connectors.get(source.kind());
    }

    KnowledgeSourceConnector.Connection connection(Source source) {
        return new KnowledgeSourceConnector.Connection(
                source.repository(),
                source.path(),
                secrets.open(source.id(), source.encryptedToken()));
    }

    int test(LibraryScope scope, UUID id, Form form) {
        var source = validate(scope, id, form, false);
        return connector(source).list(connection(source), () -> access.require(scope, LibraryAccess.Role.OWNER)).size();
    }

    @Transactional
    public UUID save(LibraryScope scope, UUID id, Form form) {
        Source s = validate(scope, id, form, true);
        try {
            if (id == null) {
                db.update(
                        """
                        INSERT INTO groundedrun.knowledge_source (id,library_id,kind,name,repository,path,enabled,interval_minutes,encrypted_token)
                        VALUES (?,?,?,?,?,?,?,?,?)
                        """,
                        s.id(),
                        s.libraryId(),
                        s.kind(),
                        s.name(),
                        s.repository(),
                        s.path(),
                        s.enabled(),
                        s.intervalMinutes(),
                        s.encryptedToken());
            } else {
                requireIdle(id);
                db.update(
                        """
                        UPDATE groundedrun.document d SET source_blocked=true FROM groundedrun.knowledge_source s
                        WHERE s.id=? AND d.source_ref=s.id AND (NOT ? OR s.path<>? OR s.encrypted_token IS DISTINCT FROM ?)
                        """,
                        id,
                        s.enabled(),
                        s.path(),
                        s.encryptedToken());
                db.update(
                        """
                        UPDATE groundedrun.knowledge_source SET name=?,path=?,enabled=?,interval_minutes=?,encrypted_token=? WHERE id=?
                        """,
                        s.name(),
                        s.path(),
                        s.enabled(),
                        s.intervalMinutes(),
                        s.encryptedToken(),
                        id);
            }
            work.fence(scope, LibraryAccess.Role.OWNER);
            schedule(s.id());
            return s.id();
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "本知识库已有相同来源和路径");
        }
    }

    void schedule(UUID id) {
        db.update(
                """
                UPDATE groundedrun.knowledge_source SET next_run_at=
                 CASE WHEN enabled AND interval_minutes>0 THEN now()+interval_minutes*interval '1 minute' END WHERE id=?
                """,
                id);
    }

    private void requireIdle(UUID id) {
        if (Boolean.TRUE.equals(
                db.queryForObject(
                        """
                        SELECT EXISTS(SELECT 1 FROM groundedrun.source_run WHERE source_ref=? AND status IN ('queued','running'))
                        """,
                        Boolean.class,
                        id)))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "知识源正在同步，请稍后再试");
    }

    @Transactional
    public UUID enqueue(LibraryScope scope, UUID id, UUID retry) {
        access.require(scope, LibraryAccess.Role.OWNER);
        var source = get(scope.library(), id, true);
        if (!source.enabled()) throw new ResponseStatusException(HttpStatus.CONFLICT, "请先启用知识源");
        requireIdle(id);
        if (retry != null
                && !Boolean.TRUE.equals(
                        db.queryForObject(
                                """
                                SELECT EXISTS(SELECT 1 FROM groundedrun.source_run WHERE id=? AND source_ref=? AND status='failed')
                                """,
                                Boolean.class,
                                retry,
                                id))) throw invalid("只能重试本知识源的失败记录");
        work.fence(scope, LibraryAccess.Role.OWNER);
        UUID run = UUID.randomUUID();
        db.update(
                "INSERT INTO groundedrun.source_run(id,source_ref,trigger_type,requested_by,work_scope) VALUES"
                        + " (?,?,?,?,?::jsonb)",
                run,
                id,
                retry == null ? "manual" : "retry",
                scope.username(), work.encode(scope));
        return run;
    }
}
