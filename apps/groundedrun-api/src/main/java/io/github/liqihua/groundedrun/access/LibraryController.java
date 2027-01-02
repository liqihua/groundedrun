package io.github.liqihua.groundedrun.access;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

import static io.github.liqihua.groundedrun.access.LibraryAccess.Role.OWNER;
import static io.github.liqihua.groundedrun.access.TenantAccess.*;
import static io.github.liqihua.groundedrun.access.TenantAccess.WorkspaceRole.WORKSPACE_ADMIN;
import static org.springframework.http.HttpStatus.*;

@RestController
@RequestMapping("/libraries")
@Transactional
class LibraryController {
    record Library(UUID id, String name, String role) {}
    record Member(String username, LibraryAccess.Role role) {}
    record Create(String name) {}
    record Transfer(String username) {}

    private final JdbcTemplate db;
    private final LibraryAccess access;
    private final TenantAccess tenants;

    LibraryController(JdbcTemplate db, LibraryAccess access, TenantAccess tenants) {
        this.db = db;
        this.access = access;
        this.tenants = tenants;
    }

    private ScopeIds directory(ScopeIds ids) {
        if (!tenants.multiTenant && ids.tenant() == null && ids.workspace() == null && ids.library() == null)
            return new ScopeIds(DEFAULT_TENANT, DEFAULT_WORKSPACE, null);
        if (ids.library() != null || ids.tenant() == null || ids.workspace() == null) throw ScopeIds.invalid();
        return ids;
    }

    @GetMapping
    List<Library> libraries(@RequestAttribute("account") String user, @RequestAttribute("ids") ScopeIds ids) {
        var parent = directory(ids);
        if (ids.workspace() != null) tenants.workspaceRole(parent.tenant(), parent.workspace(), user);
        return db.query("""
                SELECT l.id,l.name,m.role FROM groundedrun.library l
                JOIN groundedrun.active_library_member m ON m.library_id=l.id
                WHERE m.tenant_id=? AND m.workspace_id=? AND m.username=? ORDER BY l.name,l.id
                """, (rs,i) -> new Library(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)),
                parent.tenant(), parent.workspace(), user);
    }

    @PostMapping
    @ResponseStatus(CREATED)
    @ManagementChange("LIBRARY_CREATE")
    Library create(@RequestAttribute("account") String user, @RequestAttribute("ids") ScopeIds ids,
                   @RequestBody Create form) {
        var parent = directory(ids);
        tenants.lock(parent.tenant(), false);
        if (ids.workspace() == null) tenants.requirePlatform(user);
        if (tenants.workspaceRole(parent.tenant(), parent.workspace(), user) != WORKSPACE_ADMIN) throw forbidden();
        String name = name(form.name());
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO groundedrun.library(id,name,workspace_id) VALUES (?,?,?)", id, name, parent.workspace());
        db.update("""
                INSERT INTO groundedrun.library_member(library_id,workspace_id,username,role) VALUES (?,?,?,'OWNER')
                """, id, parent.workspace(), user);
        return new Library(id, name, "OWNER");
    }

    record Parents(UUID tenantId, UUID workspaceId, UUID libraryId) {}

    @GetMapping("/{libraryId}/scope")
    Parents parents(@RequestAttribute("scope") LibraryScope scope) {
        return new Parents(scope.tenant(), scope.workspace(), scope.library());
    }

    @GetMapping("/{libraryId}/members")
    List<Member> members(@RequestAttribute("scope") LibraryScope scope) {
        access.require(scope, OWNER);
        return db.query("SELECT username,role FROM groundedrun.library_member WHERE library_id=? ORDER BY username",
                (rs,i) -> new Member(rs.getString(1), LibraryAccess.Role.valueOf(rs.getString(2))), scope.library());
    }

    private void lockOwner(LibraryScope scope) {
        tenants.lock(scope.tenant(), false);
        access.require(scope, OWNER);
    }

    @PutMapping("/{libraryId}/members")
    @ResponseStatus(NO_CONTENT)
    @ManagementChange("LIBRARY_GRANT")
    void grant(@RequestAttribute("scope") LibraryScope scope, @RequestBody Member member) {
        lockOwner(scope);
        if (member.role() == null || member.role() == OWNER)
            throw new ResponseStatusException(BAD_REQUEST, "请选择编辑或只读角色");
        String name = SessionController.username(member.username());
        if (!tenants.multiTenant && DEFAULT_WORKSPACE.equals(scope.workspace())) legacyInvite(scope, name);
        if (db.update("""
                INSERT INTO groundedrun.library_member(library_id,workspace_id,username,role)
                SELECT ?,workspace_id,username,? FROM groundedrun.workspace_member
                WHERE tenant_id=? AND workspace_id=? AND username=?
                ON CONFLICT(library_id,username) DO UPDATE SET role=excluded.role WHERE library_member.role<>'OWNER'
                """, scope.library(), member.role().name(), scope.tenant(), scope.workspace(), name) == 0)
            throw conflict("请确认账号已加入当前工作空间，所有者角色需单独移交");
    }

    // Preserve the original one-step invitation only for a single installation's default administrators.
    private void legacyInvite(LibraryScope scope, String name) {
        if (tenants.member(scope.tenant(), scope.username()) != TenantRole.TENANT_ADMIN
                || tenants.workspaceRole(scope.tenant(), scope.workspace(), scope.username()) != WORKSPACE_ADMIN) return;
        db.update("""
                INSERT INTO groundedrun.tenant_member SELECT ?,username,'TENANT_MEMBER'
                FROM groundedrun.account WHERE username=? ON CONFLICT DO NOTHING
                """, scope.tenant(), name);
        db.update("""
                INSERT INTO groundedrun.workspace_member SELECT tenant_id,?,username,'WORKSPACE_MEMBER'
                FROM groundedrun.tenant_member WHERE tenant_id=? AND username=? ON CONFLICT DO NOTHING
                """, scope.workspace(), scope.tenant(), name);
    }

    @DeleteMapping("/{libraryId}/members/{username}")
    @ResponseStatus(NO_CONTENT)
    @ManagementChange("LIBRARY_REMOVE")
    void remove(@RequestAttribute("scope") LibraryScope scope, @PathVariable String username) {
        lockOwner(scope);
        if (db.update("DELETE FROM groundedrun.library_member WHERE library_id=? AND username=? AND role<>'OWNER'",
                scope.library(), SessionController.username(username)) == 0) throw conflict("该成员不存在或为知识库所有者");
    }

    @PutMapping("/{libraryId}/owner")
    @ResponseStatus(NO_CONTENT)
    @ManagementChange("LIBRARY_TRANSFER")
    void transfer(@RequestAttribute("scope") LibraryScope scope, @RequestBody Transfer form) {
        lockOwner(scope);
        String target = SessionController.username(form.username());
        if (target.equals(scope.username())) throw conflict("请选择另一名库成员");
        if (db.update("UPDATE groundedrun.library_member SET role='OWNER' WHERE library_id=? AND username=?",
                scope.library(), target) == 0) throw missing();
        db.update("UPDATE groundedrun.library_member SET role='EDITOR' WHERE library_id=? AND username=?",
                scope.library(), scope.username());
    }
}
