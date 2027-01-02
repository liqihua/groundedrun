package io.github.liqihua.groundedrun.access;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

import static io.github.liqihua.groundedrun.access.TenantAccess.*;
import static io.github.liqihua.groundedrun.access.TenantAccess.TenantRole.TENANT_ADMIN;
import static io.github.liqihua.groundedrun.access.TenantAccess.WorkspaceRole.WORKSPACE_ADMIN;
import static org.springframework.http.HttpStatus.*;

@RestController
@Transactional
class TenantController {
    record Tenant(UUID id, String name, boolean active) {}
    record Create(String name, String administrator) {}
    record State(Boolean active) {}
    record Membership(UUID id, String name, TenantRole role) {}
    record Member(String username, TenantRole role) {}
    record RoleChange(TenantRole role) {}
    record Space(UUID id, String name, WorkspaceRole role) {}
    record SpaceRole(WorkspaceRole role) {}

    private final JdbcTemplate db;
    private final TenantAccess access;

    TenantController(JdbcTemplate db, TenantAccess access) {
        this.db = db;
        this.access = access;
    }

    @GetMapping("/platform/tenants")
    List<Tenant> all(@RequestAttribute("account") String user) {
        access.requirePlatform(user);
        return db.query("SELECT id,name,active FROM groundedrun.tenant ORDER BY name,id",
                (r,i) -> new Tenant(r.getObject(1, UUID.class), r.getString(2), r.getBoolean(3)));
    }

    @PostMapping("/platform/tenants")
    @ResponseStatus(CREATED)
    Tenant create(@RequestAttribute("account") String user, @RequestBody Create form) {
        access.requirePlatform(user);
        if (!access.multiTenant) throw conflict("请先在隔离实例启用多租户模式");
        String admin = SessionController.username(form.administrator());
        var tenant = new Tenant(UUID.randomUUID(), name(form.name()), true);
        db.update("INSERT INTO groundedrun.tenant(id,name) VALUES (?,?)", tenant.id(), tenant.name());
        appoint(tenant.id(), admin);
        var workspace = UUID.randomUUID();
        db.update("INSERT INTO groundedrun.workspace(id,tenant_id,name) VALUES (?,?,'默认工作空间')",
                workspace, tenant.id());
        db.update("INSERT INTO groundedrun.workspace_member VALUES (?,?,?,'WORKSPACE_ADMIN')",
                tenant.id(), workspace, admin);
        return tenant;
    }

    @PutMapping("/platform/tenants/{tenantId}/state")
    @ResponseStatus(NO_CONTENT)
    void state(@RequestAttribute("account") String user, @PathVariable UUID tenantId, @RequestBody State form) {
        access.requirePlatform(user);
        access.lock(tenantId, true);
        if (form.active() == null) throw new ResponseStatusException(BAD_REQUEST, "请指定启用状态");
        db.update("""
                UPDATE groundedrun.tenant SET active=?,access_epoch=gen_random_uuid()
                WHERE id=? AND active<>?
                """, form.active(), tenantId, form.active());
    }

    @PutMapping("/platform/tenants/{tenantId}/administrators/{username}")
    @ResponseStatus(NO_CONTENT)
    void delegate(@RequestAttribute("account") String user, @PathVariable UUID tenantId, @PathVariable String username) {
        access.requirePlatform(user);
        access.lock(tenantId, false);
        appoint(tenantId, SessionController.username(username));
    }

    private void appoint(UUID tenant, String admin) {
        if (db.update("""
                INSERT INTO groundedrun.tenant_member(tenant_id,username,role)
                SELECT ?,username,'TENANT_ADMIN' FROM groundedrun.account WHERE username=?
                ON CONFLICT (tenant_id,username) DO UPDATE SET role=excluded.role
                """, tenant, admin) == 0) throw conflict("请确认管理员账号已注册");
    }

    @GetMapping("/tenants")
    List<Membership> mine(@RequestAttribute("account") String user) {
        return db.query("""
                SELECT t.id,t.name,m.role FROM groundedrun.tenant t
                JOIN groundedrun.tenant_member m ON m.tenant_id=t.id
                WHERE t.active AND m.username=? ORDER BY t.name,t.id
                """, (r,i) -> new Membership(r.getObject(1, UUID.class), r.getString(2),
                        TenantRole.valueOf(r.getString(3))), user);
    }

    @GetMapping("/tenants/{tenantId}/members")
    List<Member> members(@RequestAttribute("account") String user, @PathVariable UUID tenantId) {
        access.requireAdmin(tenantId, user);
        return db.query("""
                SELECT username,role FROM groundedrun.tenant_member WHERE tenant_id=? ORDER BY username
                """, (r,i) -> new Member(r.getString(1), TenantRole.valueOf(r.getString(2))), tenantId);
    }

    @PostMapping("/tenants/{tenantId}/members")
    @ResponseStatus(CREATED)
    void add(@RequestAttribute("account") String user, @PathVariable UUID tenantId, @RequestBody Member member) {
        access.lock(tenantId, false);
        access.requireAdmin(tenantId, user);
        String target = SessionController.username(member.username());
        if (member.role() == null) throw new ResponseStatusException(BAD_REQUEST, "请选择租户角色");
        if (db.update("""
                INSERT INTO groundedrun.tenant_member(tenant_id,username,role)
                SELECT ?,username,? FROM groundedrun.account WHERE username=? ON CONFLICT DO NOTHING
                """, tenantId, member.role().name(), target) == 0) throw conflict("账号尚未注册或已是租户成员");
    }

    @PutMapping("/tenants/{tenantId}/members/{username}")
    @ResponseStatus(NO_CONTENT)
    void change(@RequestAttribute("account") String user, @PathVariable UUID tenantId,
                @PathVariable String username, @RequestBody RoleChange form) {
        access.lock(tenantId, false);
        access.requireAdmin(tenantId, user);
        String target = SessionController.username(username);
        if (form.role() == null) throw new ResponseStatusException(BAD_REQUEST, "请选择租户角色");
        if (form.role() != TENANT_ADMIN) checkAdmin(tenantId, target);
        if (db.update("UPDATE groundedrun.tenant_member SET role=? WHERE tenant_id=? AND username=?",
                form.role().name(), tenantId, target) == 0) throw missing();
    }

    private void checkAdmin(UUID tenant, String target) {
        if (access.member(tenant, target) == TENANT_ADMIN && !db.queryForObject("""
                SELECT EXISTS(SELECT FROM groundedrun.tenant_member
                WHERE tenant_id=? AND username<>? AND role='TENANT_ADMIN')
                """, Boolean.class, tenant, target)) throw conflict("请先委派另一名租户管理员");
    }

    @DeleteMapping("/tenants/{tenantId}/members/{username}")
    @ResponseStatus(NO_CONTENT)
    void remove(@RequestAttribute("account") String user, @PathVariable UUID tenantId,
                @PathVariable String username) {
        access.lock(tenantId, false);
        access.requireAdmin(tenantId, user);
        String target = SessionController.username(username);
        checkAdmin(tenantId, target);
        if (db.queryForObject("""
                SELECT EXISTS(SELECT FROM groundedrun.active_library_member m
                WHERE m.tenant_id=? AND m.username=? AND m.role='OWNER' AND NOT EXISTS (
                    SELECT FROM groundedrun.library_member o WHERE o.library_id=m.library_id
                    AND o.role='OWNER' AND o.username<>m.username))
                """, Boolean.class, tenantId, target)) throw conflict("请先移交知识库所有权");
        if (db.queryForObject("""
                SELECT EXISTS(SELECT FROM groundedrun.workspace_member m
                WHERE m.tenant_id=? AND m.username=? AND m.role='WORKSPACE_ADMIN' AND NOT EXISTS (
                    SELECT FROM groundedrun.workspace_member a WHERE a.workspace_id=m.workspace_id
                    AND a.role='WORKSPACE_ADMIN' AND a.username<>m.username))
                """, Boolean.class, tenantId, target)) throw conflict("请先指定另一名空间管理员");
        // The composite foreign keys revoke only grants in this tenant. Personal history is retained.
        db.update("DELETE FROM groundedrun.tenant_member WHERE tenant_id=? AND username=?", tenantId, target);
    }

    @GetMapping("/tenants/{tenantId}/workspaces")
    List<Space> spaces(@RequestAttribute("account") String user, @PathVariable UUID tenantId) {
        access.member(tenantId, user);
        return db.query("""
                SELECT w.id,w.name,m.role FROM groundedrun.workspace w
                JOIN groundedrun.workspace_member m ON m.workspace_id=w.id
                WHERE w.tenant_id=? AND m.username=? ORDER BY w.name,w.id
                """, (r,i) -> new Space(r.getObject(1, UUID.class), r.getString(2),
                        WorkspaceRole.valueOf(r.getString(3))), tenantId, user);
    }

    // Explicit enrolment in an existing workspace. Tenant membership alone grants no content.
    @PutMapping("/tenants/{tenantId}/workspaces/{workspaceId}/members/{username}")
    @ResponseStatus(NO_CONTENT)
    void enroll(@RequestAttribute("account") String user, @PathVariable UUID tenantId, @PathVariable UUID workspaceId,
                @PathVariable String username, @RequestBody SpaceRole form) {
        access.lock(tenantId, false);
        if (form.role() == null) throw new ResponseStatusException(BAD_REQUEST, "请选择空间角色");
        if (form.role() == WORKSPACE_ADMIN) {
            access.requireAdmin(tenantId, user);
            if (!db.queryForObject("SELECT EXISTS(SELECT FROM groundedrun.workspace WHERE tenant_id=? AND id=?)",
                    Boolean.class, tenantId, workspaceId)) throw missing();
        } else if (access.workspaceRole(tenantId, workspaceId, user) != WORKSPACE_ADMIN) throw forbidden();
        String target = SessionController.username(username);
        access.member(tenantId, target);
        if (db.update("""
                INSERT INTO groundedrun.workspace_member(tenant_id,workspace_id,username,role) VALUES (?,?,?,?)
                ON CONFLICT (workspace_id,username) DO UPDATE SET role=excluded.role
                WHERE workspace_member.role<>'WORKSPACE_ADMIN' OR excluded.role='WORKSPACE_ADMIN'
                """, tenantId, workspaceId, target, form.role().name()) == 0) throw conflict("不能覆盖已有的空间管理员");
    }
}
