package io.github.liqihua.groundedrun.access;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

@RestController
@Transactional
class ManagementAuditController {
    enum Result { SUCCESS, DENIED, FAILED }
    record Filter(UUID filterTenant, UUID filterWorkspace, UUID filterLibrary, UUID requestId,
                  String actor, String action, Result result, Instant from, Instant until, UUID before, Integer limit) {}
    record Event(String id, Instant occurredAt, UUID requestId, String actor, UUID tenantId, UUID workspaceId,
                 UUID libraryId, String action, String targetType, String targetId, String previousValue,
                 String nextValue, String result, Integer errorStatus) {}
    record Page(List<Event> items, String next) {}

    private final TenantAccess access;
    private final JdbcTemplate db;

    ManagementAuditController(TenantAccess access, JdbcTemplate db) {
        this.access = access;
        this.db = db;
    }

    @GetMapping("/platform/audit")
    Page platform(@RequestAttribute("account") String user, @ModelAttribute Filter filter) {
        access.requirePlatform(user);
        return page(null, filter);
    }

    @GetMapping("/tenants/{tenantId}/audit")
    Page tenant(@RequestAttribute("account") String user, @PathVariable UUID tenantId, @ModelAttribute Filter filter) {
        // Serialize the privilege check and page read with revocation and suspension.
        if (db.queryForList("SELECT id FROM groundedrun.tenant WHERE id=? AND active FOR SHARE",
                UUID.class, tenantId).isEmpty()) throw TenantAccess.missing();
        access.requireAdmin(tenantId, user);
        return page(tenantId, filter);
    }

    private Page page(UUID tenant, Filter f) {
        int limit = f.limit == null ? 30 : f.limit;
        if (limit < 1 || limit > 100
                || (f.from != null && f.until != null && !f.from.isBefore(f.until))
                || (f.action != null && !f.action.matches("[A-Z_]{1,48}")))
            throw new ResponseStatusException(BAD_REQUEST, "请检查审计筛选条件");
        var sql = new StringBuilder("""
                SELECT id,occurred_at,request_id,actor,tenant_id,workspace_id,library_id,action,
                       target_type,target_id,previous_value,next_value,result,error_status
                FROM groundedrun.management_audit WHERE
                """);
        var args = new ArrayList<>();
        String visible = tenant == null
                ? "(tenant_id IS NULL OR action IN ('TENANT_CREATE','TENANT_STATE','TENANT_DELEGATE'))"
                : "tenant_id=?";
        sql.append(visible);
        if (tenant != null) args.add(tenant);
        // Neither a global sequence nor a foreign cursor can disclose activity outside this view.
        if (f.before != null) {
            sql.append(" AND (occurred_at,id)<(SELECT occurred_at,id FROM groundedrun.management_audit WHERE id=? AND ")
                    .append(visible).append(")");
            args.add(f.before);
            if (tenant != null) args.add(tenant);
        }
        add(sql, args, "tenant_id=?", f.filterTenant);
        add(sql, args, "workspace_id=?", f.filterWorkspace);
        add(sql, args, "library_id=?", f.filterLibrary);
        add(sql, args, "request_id=?", f.requestId);
        add(sql, args, "actor=?", f.actor == null ? null : SessionController.username(f.actor));
        add(sql, args, "action=?", f.action);
        add(sql, args, "result=?", f.result == null ? null : f.result.name());
        add(sql, args, "occurred_at>=?", f.from == null ? null : java.sql.Timestamp.from(f.from));
        add(sql, args, "occurred_at<?", f.until == null ? null : java.sql.Timestamp.from(f.until));
        args.add(limit + 1);
        var rows = db.query(sql.append(" ORDER BY occurred_at DESC,id DESC LIMIT ?").toString(),
                (r,i) -> new Event(r.getString(1), r.getTimestamp(2).toInstant(), r.getObject(3, UUID.class),
                        r.getString(4), r.getObject(5, UUID.class), r.getObject(6, UUID.class), r.getObject(7, UUID.class),
                        r.getString(8), r.getString(9), r.getString(10), r.getString(11), r.getString(12),
                        r.getString(13), r.getObject(14, Integer.class)), args.toArray());
        return rows.size() > limit ? new Page(rows.subList(0, limit), rows.get(limit - 1).id) : new Page(rows, null);
    }

    private static void add(StringBuilder sql, List<Object> args, String predicate, Object value) {
        if (value != null) {
            sql.append(" AND ").append(predicate);
            args.add(value);
        }
    }
}
