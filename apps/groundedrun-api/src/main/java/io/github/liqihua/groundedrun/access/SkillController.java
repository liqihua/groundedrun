package io.github.liqihua.groundedrun.access;

import io.github.liqihua.groundedrun.access.LibraryAccess.Role;
import io.github.liqihua.groundedrun.skills.SkillPackage;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Instant;
import java.util.*;

import static org.springframework.http.HttpStatus.*;

@RestController
@RequestMapping("/chat/agent/skills")
@Transactional
class SkillController {
    record Version(UUID skillId, String name, UUID id, int version, Instant createdAt, String author,
                   String description, List<String> tags, List<String> keywords, String digest, boolean zip,
                   String status, String reviewer, String note, Instant reviewedAt, boolean canReview,
                   UUID revision, boolean active, Role role) {}
    record Review(JsonNode approved, String note) {}
    record Activation(UUID revision, UUID versionId, Role role) {}

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final LibraryAccess access;
    private final TenantAccess tenants;
    private final WorkAccess work;

    SkillController(JdbcTemplate db, ObjectMapper json, LibraryAccess access, TenantAccess tenants, WorkAccess work) {
        this.db = db;
        this.json = json;
        this.access = access;
        this.tenants = tenants;
        this.work = work;
    }

    private void require(LibraryScope scope, Role role) {
        access.require(scope, role);
        work.fence(scope, role);
    }

    private void write(LibraryScope scope, Role role) {
        require(scope, role);
        ManagementAudit.bindToolChange(db, scope.library());
    }

    private boolean reviewer(LibraryScope scope) {
        return access.role(scope) == Role.OWNER ||
                tenants.workspaceRole(scope.tenant(), scope.workspace(), scope.username()) == TenantAccess.WorkspaceRole.WORKSPACE_ADMIN;
    }

    @GetMapping
    List<Version> list(@RequestAttribute("scope") LibraryScope scope) {
        require(scope, Role.EDITOR);
        boolean review = reviewer(scope);
        return db.query("""
                SELECT s.id,s.name,v.id,v.version,v.created_at,v.author,v.definition->>'description',
                       v.definition->'tags',v.definition->'keywords',v.digest,v.definition->>'zip',
                       CASE WHEN r.approved THEN 'APPROVED' WHEN NOT r.approved THEN 'REJECTED' ELSE 'PENDING' END,
                       r.reviewer,r.note,r.reviewed_at,s.revision,s.active_version=v.id,s.min_role
                FROM groundedrun.skill s JOIN groundedrun.skill_version v ON v.skill_id=s.id
                LEFT JOIN groundedrun.skill_review r ON r.version_id=v.id
                WHERE s.library_id=? ORDER BY s.name,v.version DESC
                """, (r,i) -> new Version(r.getObject(1,UUID.class), r.getString(2), r.getObject(3,UUID.class),
                r.getInt(4), r.getTimestamp(5).toInstant(), r.getString(6), r.getString(7),
                List.of(json.readValue(r.getString(8),String[].class)), List.of(json.readValue(r.getString(9),String[].class)),
                r.getString(10), r.getBoolean(11), r.getString(12), r.getString(13), r.getString(14),
                r.getTimestamp(15) == null ? null : r.getTimestamp(15).toInstant(),
                review && r.getString(13) == null && !scope.username().equals(r.getString(6)),
                r.getObject(16,UUID.class), r.getBoolean(17), Role.valueOf(r.getString(18))), scope.library());
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(CREATED)
    @ManagementChange("SKILL_UPLOAD")
    Map<String,UUID> upload(@RequestAttribute("scope") LibraryScope scope, @RequestParam MultipartFile file) throws IOException {
        access.require(scope, Role.EDITOR);
        if (file.getSize() > SkillPackage.MAX_BYTES) throw new ResponseStatusException(BAD_REQUEST, "技能包不能超过 64 KiB");
        var bytes = file.getBytes();
        var definition = SkillPackage.parse(file.getOriginalFilename(), bytes);
        write(scope, Role.EDITOR);
        db.update("INSERT INTO groundedrun.skill(library_id,name) VALUES(?,?) ON CONFLICT DO NOTHING",
                scope.library(), definition.name());
        var id = db.query("""
                INSERT INTO groundedrun.skill_version(skill_id,version,author,definition,package)
                SELECT s.id,coalesce(max(v.version),0)+1,?,?::jsonb,?
                FROM groundedrun.skill s LEFT JOIN groundedrun.skill_version v ON v.skill_id=s.id
                WHERE s.library_id=? AND s.name=? GROUP BY s.id
                ON CONFLICT (skill_id,digest) DO NOTHING RETURNING id
                """, (r,i) -> r.getObject(1,UUID.class), scope.username(), json.writeValueAsString(definition),
                bytes, scope.library(), definition.name()).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(CONFLICT, "已存在完全相同的技能包"));
        return Map.of("id", id);
    }

    private static final String VERSION = """
            FROM groundedrun.skill s JOIN groundedrun.skill_version v ON v.skill_id=s.id
            WHERE s.library_id=? AND v.id=?
            """;

    @GetMapping("/{versionId}")
    SkillPackage preview(@RequestAttribute("scope") LibraryScope scope, @PathVariable("versionId") UUID id) {
        require(scope, Role.EDITOR);
        return db.query("SELECT v.definition " + VERSION, (r,i) -> json.readValue(r.getString(1),SkillPackage.class),
                scope.library(), id).stream().findFirst().orElseThrow(TenantAccess::missing);
    }

    @GetMapping("/{versionId}/download")
    ResponseEntity<byte[]> download(@RequestAttribute("scope") LibraryScope scope, @PathVariable("versionId") UUID id) {
        require(scope, Role.EDITOR);
        return db.query("SELECT s.name,v.version,v.definition->>'zip',v.package " + VERSION, (r,i) -> {
            var name = r.getString(1) + "-v" + r.getInt(2) + (r.getBoolean(3) ? ".zip" : ".md");
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(name).build().toString())
                    .body(r.getBytes(4));
        }, scope.library(), id).stream().findFirst().orElseThrow(TenantAccess::missing);
    }

    @PostMapping("/{versionId}/review")
    @ResponseStatus(NO_CONTENT)
    @ManagementChange("SKILL_REVIEW")
    void review(@RequestAttribute("scope") LibraryScope scope, @PathVariable("versionId") UUID id, @RequestBody Review form) {
        write(scope, Role.EDITOR);
        if (!reviewer(scope)) throw TenantAccess.forbidden();
        if (form.approved == null || !form.approved.isBoolean() || form.note == null || form.note.isBlank() || form.note.length() > 500 ||
                form.note.indexOf(0) >= 0) throw new ResponseStatusException(BAD_REQUEST, "请填写 1 至 500 字的审核意见");
        var author = db.query("SELECT v.author " + VERSION, (r,i) -> r.getString(1), scope.library(), id)
                .stream().findFirst().orElseThrow(TenantAccess::missing);
        if (author.equals(scope.username())) throw new ResponseStatusException(FORBIDDEN, "提交人不能审核自己的版本");
        if (db.update("""
                INSERT INTO groundedrun.skill_review(version_id,skill_id,author,approved,reviewer,note)
                SELECT v.id,s.id,v.author,?,?,?
                """ + VERSION + " ON CONFLICT DO NOTHING", form.approved.asBoolean(), scope.username(), form.note.strip(),
                scope.library(), id) != 1) throw new ResponseStatusException(CONFLICT, "此版本已审核");
    }

    @PutMapping("/{skillId}/activation")
    @ResponseStatus(NO_CONTENT)
    @ManagementChange("SKILL_ACTIVATE")
    void activate(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID skillId, @RequestBody Activation form) {
        write(scope, Role.OWNER);
        if (form.revision == null || (form.versionId == null) != (form.role == null))
            throw new ResponseStatusException(BAD_REQUEST, "请核对技能版本与最低角色");
        if (form.versionId != null && !Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM groundedrun.skill_review r JOIN groundedrun.skill s ON s.id=r.skill_id
                  WHERE s.library_id=? AND s.id=? AND r.version_id=? AND r.approved)
                """, Boolean.class, scope.library(), skillId, form.versionId)))
            throw new ResponseStatusException(CONFLICT, "只能启用本技能审核通过的版本");
        if (db.update("""
                UPDATE groundedrun.skill SET active_version=?, min_role=?, revision=gen_random_uuid()
                WHERE library_id=? AND id=? AND revision=?
                """, form.versionId, form.role == null ? "OWNER" : form.role.name(), scope.library(), skillId, form.revision) != 1)
            throw new ResponseStatusException(CONFLICT, "技能状态已改变，请刷新后重试");
    }
}
