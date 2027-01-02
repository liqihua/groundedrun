package io.github.liqihua.groundedrun.access;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

import static org.springframework.http.HttpStatus.*;

@Service
class TenantAccess {
    static final UUID DEFAULT_TENANT = UUID.fromString("00000000-0000-0000-0000-000000000002");
    static final UUID DEFAULT_WORKSPACE = UUID.fromString("00000000-0000-0000-0000-000000000003");

    enum TenantRole { TENANT_ADMIN, TENANT_MEMBER }
    enum WorkspaceRole { WORKSPACE_ADMIN, WORKSPACE_MEMBER }

    private final JdbcTemplate db;
    final boolean multiTenant;

    TenantAccess(JdbcTemplate db, @Value("${groundedrun.multi-tenant:false}") boolean multiTenant) {
        this.db = db;
        this.multiTenant = multiTenant;
    }

    // A second tenant must never silently enable the legacy defaults on a misconfigured instance.
    void checkMode() {
        if (!multiTenant && db.queryForObject("SELECT EXISTS(SELECT FROM groundedrun.tenant WHERE id<>?)",
                Boolean.class, DEFAULT_TENANT))
            throw new ResponseStatusException(SERVICE_UNAVAILABLE, "存在多租户数据，请启用多租户模式");
    }

    boolean canCreateDefaultLibrary(String user) {
        return !multiTenant && db.queryForObject("""
                SELECT EXISTS(SELECT FROM groundedrun.platform_admin a
                JOIN groundedrun.workspace_member m ON m.username=a.username
                JOIN groundedrun.tenant t ON t.id=m.tenant_id AND t.active
                JOIN groundedrun.workspace w ON w.id=m.workspace_id AND NOT w.archived
                WHERE a.username=? AND t.id=? AND m.workspace_id=? AND m.role='WORKSPACE_ADMIN')
                """, Boolean.class, user, DEFAULT_TENANT, DEFAULT_WORKSPACE);
    }

    boolean platformAdmin(String user) {
        return db.queryForObject("SELECT EXISTS(SELECT FROM groundedrun.platform_admin WHERE username=?)",
                Boolean.class, user);
    }

    void requirePlatform(String user) {
        if (!platformAdmin(user)) throw forbidden();
    }

    // Serialize all membership and lifecycle writes on one tenant row. Check privileges AFTER acquiring it.
    void lock(UUID tenant, boolean allowInactive) {
        var states = db.queryForList("SELECT active FROM groundedrun.tenant WHERE id=? FOR UPDATE",
                Boolean.class, tenant);
        if (states.isEmpty() || (!allowInactive && !states.getFirst())) throw missing();
    }

    TenantRole member(UUID tenant, String user) {
        return db.queryForList("""
                SELECT m.role FROM groundedrun.tenant_member m JOIN groundedrun.tenant t ON t.id=m.tenant_id
                WHERE t.id=? AND t.active AND m.username=?
                """, String.class, tenant, user).stream().findFirst()
                .map(TenantRole::valueOf).orElseThrow(TenantAccess::missing);
    }

    void requireAdmin(UUID tenant, String user) {
        if (member(tenant, user) != TenantRole.TENANT_ADMIN) throw forbidden();
    }

    WorkspaceRole workspaceRole(UUID tenant, UUID workspace, String user) {
        return db.queryForList("""
                SELECT m.role FROM groundedrun.workspace_member m JOIN groundedrun.tenant t ON t.id=m.tenant_id
                JOIN groundedrun.workspace w ON w.id=m.workspace_id AND NOT w.archived
                WHERE t.id=? AND t.active AND m.workspace_id=? AND m.username=?
                """, String.class, tenant, workspace, user).stream().findFirst()
                .map(WorkspaceRole::valueOf).orElseThrow(TenantAccess::missing);
    }

    void protectOwners(UUID tenant, UUID workspace, String target) {
        // Include archived workspaces: a later restore must not produce a library without an owner.
        if (db.queryForObject("""
                SELECT EXISTS(SELECT FROM groundedrun.library_member m
                JOIN groundedrun.workspace w ON w.id=m.workspace_id
                WHERE w.tenant_id=? AND (?::uuid IS NULL OR w.id=?) AND m.username=? AND m.role='OWNER'
                AND NOT EXISTS (SELECT FROM groundedrun.library_member o WHERE o.library_id=m.library_id
                                AND o.role='OWNER' AND o.username<>m.username))
                """, Boolean.class, tenant, workspace, workspace, target)) throw conflict("请先移交知识库所有权");
    }

    static String name(String input) {
        if (input == null || input.isBlank() || input.strip().length() > 120 || input.indexOf(0) >= 0)
            throw new ResponseStatusException(BAD_REQUEST, "名称须为 1 至 120 个字符");
        return input.strip();
    }

    static ResponseStatusException missing() {
        return new ResponseStatusException(NOT_FOUND, "找不到资源");
    }

    static ResponseStatusException forbidden() {
        return new ResponseStatusException(FORBIDDEN, "没有该操作的权限");
    }

    static ResponseStatusException conflict(String reason) {
        return new ResponseStatusException(CONFLICT, reason);
    }
}
