package io.github.liqihua.groundedrun.access;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

import static io.github.liqihua.groundedrun.access.TenantAccess.*;
import static io.github.liqihua.groundedrun.access.TenantAccess.WorkspaceRole.WORKSPACE_ADMIN;
import static org.springframework.http.HttpStatus.*;

@RestController
@RequestMapping("/tenants/{tenantId}/workspaces")
@Transactional
class WorkspaceController {
    record Space(UUID id, String name, WorkspaceRole role) {}
    record Directory(UUID id, String name, boolean archived) {}
    record Create(String name, String administrator) {}
    record Rename(String name) {}
    record State(Boolean archived) {}
    record Member(String username, WorkspaceRole role) {}
    record Grant(WorkspaceRole role) {}

    private final JdbcTemplate db;
    private final TenantAccess access;

    WorkspaceController(JdbcTemplate db, TenantAccess access) {
        this.db = db;
        this.access = access;
    }

    @GetMapping
    List<Space> mine(@RequestAttribute("account") String user, @PathVariable UUID tenantId) {
        access.member(tenantId, user);
        return db.query("""
                SELECT w.id,w.name,m.role FROM groundedrun.workspace w
                JOIN groundedrun.workspace_member m ON m.workspace_id=w.id
                WHERE w.tenant_id=? AND NOT w.archived AND m.username=? ORDER BY w.name,w.id
                """, (r,i) -> new Space(r.getObject(1, UUID.class), r.getString(2),
                        WorkspaceRole.valueOf(r.getString(3))), tenantId, user);
    }

    // The administration directory contains metadata only. It is never a source of selectable spaces.
    @GetMapping("/manage")
    List<Directory> manage(@RequestAttribute("account") String user, @PathVariable UUID tenantId) {
        access.requireAdmin(tenantId, user);
        return db.query("""
                SELECT id,name,archived FROM groundedrun.workspace WHERE tenant_id=? ORDER BY archived,name,id
                """, (r,i) -> new Directory(r.getObject(1, UUID.class), r.getString(2), r.getBoolean(3)), tenantId);
    }

    @PostMapping
    @ResponseStatus(CREATED)
    @ManagementChange("WORKSPACE_CREATE")
    Directory create(@RequestAttribute("account") String user, @PathVariable UUID tenantId, @RequestBody Create form) {
        access.lock(tenantId, false);
        access.requireAdmin(tenantId, user);
        String admin = SessionController.username(form.administrator());
        access.member(tenantId, admin);
        var space = new Directory(UUID.randomUUID(), name(form.name()), false);
        db.update("INSERT INTO groundedrun.workspace(id,tenant_id,name) VALUES (?,?,?)",
                space.id(), tenantId, space.name());
        db.update("INSERT INTO groundedrun.workspace_member VALUES (?,?,?,'WORKSPACE_ADMIN')",
                tenantId, space.id(), admin);
        return space;
    }

    private void requireManager(UUID tenant, UUID space, String user) {
        if (access.workspaceRole(tenant, space, user) != WORKSPACE_ADMIN) throw forbidden();
    }

    @PutMapping("/{workspaceId}")
    @ResponseStatus(NO_CONTENT)
    @ManagementChange("WORKSPACE_RENAME")
    void rename(@RequestAttribute("account") String user, @PathVariable UUID tenantId,
                @PathVariable UUID workspaceId, @RequestBody Rename form) {
        access.lock(tenantId, false);
        requireManager(tenantId, workspaceId, user);
        db.update("UPDATE groundedrun.workspace SET name=? WHERE tenant_id=? AND id=?",
                name(form.name()), tenantId, workspaceId);
    }

    @PutMapping("/{workspaceId}/state")
    @ResponseStatus(NO_CONTENT)
    @ManagementChange("WORKSPACE_STATE")
    void state(@RequestAttribute("account") String user, @PathVariable UUID tenantId,
               @PathVariable UUID workspaceId, @RequestBody State form) {
        access.lock(tenantId, false);
        access.requireAdmin(tenantId, user);
        if (form.archived() == null) throw new ResponseStatusException(BAD_REQUEST, "请指定归档状态");
        if (db.update("""
                UPDATE groundedrun.workspace
                SET archived=?,access_epoch=CASE WHEN archived<>? THEN gen_random_uuid() ELSE access_epoch END
                WHERE id=? AND tenant_id=?
                """, form.archived(), form.archived(), workspaceId, tenantId) == 0) throw missing();
    }

    @GetMapping("/{workspaceId}/members")
    List<Member> members(@RequestAttribute("account") String user, @PathVariable UUID tenantId,
                         @PathVariable UUID workspaceId) {
        requireManager(tenantId, workspaceId, user);
        return db.query("""
                SELECT username,role FROM groundedrun.workspace_member
                WHERE tenant_id=? AND workspace_id=? ORDER BY role,username
                """, (r,i) -> new Member(r.getString(1), WorkspaceRole.valueOf(r.getString(2))), tenantId, workspaceId);
    }

    private void protectManager(UUID tenant, UUID space, String target, String user) {
        if (db.queryForObject("""
                SELECT EXISTS(SELECT FROM groundedrun.workspace_member
                WHERE workspace_id=? AND username=? AND role='WORKSPACE_ADMIN')
                """, Boolean.class, space, target)) {
            access.requireAdmin(tenant, user);
            if (!db.queryForObject("""
                    SELECT EXISTS(SELECT FROM groundedrun.workspace_member
                    WHERE workspace_id=? AND username<>? AND role='WORKSPACE_ADMIN')
                    """, Boolean.class, space, target)) throw conflict("请先指定另一名空间管理员");
        }
    }

    @PutMapping("/{workspaceId}/members/{username}")
    @ResponseStatus(NO_CONTENT)
    @ManagementChange("WORKSPACE_GRANT")
    void grant(@RequestAttribute("account") String user, @PathVariable UUID tenantId, @PathVariable UUID workspaceId,
               @PathVariable String username, @RequestBody Grant form) {
        access.lock(tenantId, false);
        if (form.role() == null) throw new ResponseStatusException(BAD_REQUEST, "请选择空间角色");
        String target = SessionController.username(username);
        if (form.role() == WORKSPACE_ADMIN) {
            access.requireAdmin(tenantId, user);
            if (!db.queryForObject("""
                    SELECT EXISTS(SELECT FROM groundedrun.workspace WHERE tenant_id=? AND id=? AND NOT archived)
                    """, Boolean.class, tenantId, workspaceId)) throw missing();
        } else {
            requireManager(tenantId, workspaceId, user);
            protectManager(tenantId, workspaceId, target, user);
        }
        access.member(tenantId, target);
        db.update("""
                INSERT INTO groundedrun.workspace_member(tenant_id,workspace_id,username,role) VALUES (?,?,?,?)
                ON CONFLICT (workspace_id,username) DO UPDATE SET role=excluded.role
                """, tenantId, workspaceId, target, form.role().name());
    }

    @DeleteMapping("/{workspaceId}/members/{username}")
    @ResponseStatus(NO_CONTENT)
    @ManagementChange("WORKSPACE_REMOVE")
    void remove(@RequestAttribute("account") String user, @PathVariable UUID tenantId,
                @PathVariable UUID workspaceId, @PathVariable String username) {
        access.lock(tenantId, false);
        requireManager(tenantId, workspaceId, user);
        String target = SessionController.username(username);
        protectManager(tenantId, workspaceId, target, user);
        access.protectOwners(tenantId, workspaceId, target);
        if (db.update("""
                DELETE FROM groundedrun.workspace_member WHERE tenant_id=? AND workspace_id=? AND username=?
                """, tenantId, workspaceId, target) == 0) throw missing();
    }
}
