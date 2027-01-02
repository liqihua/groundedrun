package io.github.liqihua.groundedrun.access;

import io.github.liqihua.groundedrun.models.ModelUsage;
import io.github.liqihua.groundedrun.models.WorkspaceModels;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.UUID;
import static org.springframework.http.HttpStatus.*;

@RestController
@RequestMapping("/tenants/{tenantId}/workspaces/{workspaceId}/models")
class ModelController {
    record Probe(UUID revision) {}

    private final WorkspaceModels models;
    private final ModelUsage usage;
    private final TenantAccess access;
    private final JdbcTemplate db;
    private final ObjectReader policies;

    ModelController(WorkspaceModels models, ModelUsage usage, TenantAccess access, JdbcTemplate db, ObjectMapper json) {
        this.models = models;
        this.usage = usage;
        this.access = access;
        this.db = db;
        policies = json.readerFor(WorkspaceModels.Policy.class)
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
    }

    private void require(UUID tenant, UUID workspace, String user) {
        if (access.workspaceRole(tenant,workspace,user) != TenantAccess.WorkspaceRole.WORKSPACE_ADMIN)
            throw TenantAccess.forbidden();
    }

    private void lockReader(UUID tenant, UUID workspace, String user) {
        if (db.queryForList("SELECT id FROM groundedrun.tenant WHERE id=? AND active FOR SHARE",
                UUID.class, tenant).isEmpty()) throw TenantAccess.missing();
        require(tenant,workspace,user);
    }

    @GetMapping
    @Transactional
    WorkspaceModels.Settings get(@RequestAttribute("account") String user, @PathVariable UUID tenantId,
                                 @PathVariable UUID workspaceId) {
        lockReader(tenantId,workspaceId,user);
        return models.settings(workspaceId);
    }

    @PutMapping(consumes = "application/json")
    @Transactional
    @ManagementChange("MODEL_CONFIGURE")
    WorkspaceModels.Settings save(@RequestAttribute("account") String user, @PathVariable UUID tenantId,
                                  @PathVariable UUID workspaceId, @RequestBody byte[] body) {
        access.lock(tenantId,false);
        require(tenantId,workspaceId,user);
        try {
            WorkspaceModels.Policy form = policies.readValue(body);
            if (form == null) throw new ResponseStatusException(BAD_REQUEST, "配置不能为空");
            return models.save(workspaceId,form);
        } catch (JacksonException malformed) {
            throw new ResponseStatusException(BAD_REQUEST, "请检查配置字段，调用次数和 Token 上限必须为整数");
        }
    }

    @PostMapping("/test")
    @ResponseStatus(NO_CONTENT)
    void test(@RequestAttribute("account") String user, @PathVariable UUID tenantId,
              @PathVariable UUID workspaceId, @RequestBody Probe probe) {
        require(tenantId,workspaceId,user);
        models.test(tenantId,workspaceId,user,probe.revision());
        require(tenantId,workspaceId,user);
    }

    @GetMapping("/usage")
    @Transactional
    ModelUsage.Report usage(@RequestAttribute("account") String user, @PathVariable UUID tenantId,
                            @PathVariable UUID workspaceId, @RequestParam(required=false) YearMonth month) {
        lockReader(tenantId,workspaceId,user);
        if (month != null && (month.getYear()<2000 || month.getYear()>9999))
            throw new ResponseStatusException(BAD_REQUEST, "月份无效");
        return usage.report(tenantId,workspaceId,month==null ? YearMonth.now(ZoneOffset.UTC) : month);
    }
}
