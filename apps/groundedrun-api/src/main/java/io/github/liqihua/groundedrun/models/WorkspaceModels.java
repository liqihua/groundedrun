package io.github.liqihua.groundedrun.models;

import io.github.liqihua.groundedrun.access.LibraryScope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.springframework.http.HttpStatus.*;

@Service
public class WorkspaceModels {
    public record Provider(String id, String protocol, List<String> models, boolean credential, boolean ready) {}
    public record Policy(UUID revision, String provider, String model, Boolean enabled, BigDecimal inputPrice,
                         BigDecimal outputPrice, Long callLimit, Long tokenLimit, BigDecimal costLimit) {}
    public record Settings(Policy policy, List<Provider> providers) {}
    public record Context(UUID tenant, UUID workspace, String actor, LibraryScope scope, UUID runId, Policy policy) {}

    public static final class Unavailable extends RuntimeException {
        public Unavailable(String message) { super(message); }
    }

    private final JdbcTemplate db;
    private final ProviderCatalog catalog;
    private final ModelUsage usage;

    WorkspaceModels(JdbcTemplate db, ProviderCatalog catalog, ModelUsage usage) {
        this.db = db;
        this.catalog = catalog;
        this.usage = usage;
    }

    public Policy policy(UUID workspace) {
        return db.queryForObject("""
                SELECT revision,provider,coalesce(model,?),enabled,input_price,output_price,call_limit,token_limit,cost_limit
                FROM groundedrun.workspace_model WHERE workspace_id=?
                """, (rs, i) -> new Policy(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                rs.getBoolean(4), rs.getBigDecimal(5), rs.getBigDecimal(6), rs.getObject(7, Long.class),
                rs.getObject(8, Long.class), rs.getBigDecimal(9)), catalog.defaultModel(), workspace);
    }

    public boolean ready(UUID workspace, Policy policy) {
        return catalog.available(workspace).stream().anyMatch(provider -> provider.id().equals(policy.provider())
                && provider.ready() && provider.models().contains(policy.model()));
    }

    public Settings settings(UUID workspace) {
        return new Settings(policy(workspace), catalog.available(workspace));
    }

    private boolean amount(BigDecimal value) {
        return value != null && value.signum() >= 0 && value.scale() <= 6 && value.precision() - value.scale() <= 10;
    }

    private boolean limit(Long value) {
        return value == null || (value >= 0 && value <= 9_000_000_000_000_000L);
    }

    public Settings save(UUID workspace, Policy form) {
        if (form.revision == null || form.enabled == null || !catalog.contains(workspace, form.provider, form.model)
                || !amount(form.inputPrice) || !amount(form.outputPrice) || !limit(form.callLimit)
                || !limit(form.tokenLimit) || (form.costLimit != null && !amount(form.costLimit)))
            throw new ResponseStatusException(BAD_REQUEST, "请检查模型授权、单价和月度预算");
        if (db.update("""
                UPDATE groundedrun.workspace_model SET revision=gen_random_uuid(),provider=?,model=?,enabled=?,
                    input_price=?,output_price=?,call_limit=?,token_limit=?,cost_limit=?
                WHERE workspace_id=? AND revision=?
                """, form.provider, form.model, form.enabled, form.inputPrice, form.outputPrice,
                form.callLimit, form.tokenLimit, form.costLimit, workspace, form.revision) != 1)
            throw new ResponseStatusException(CONFLICT, "配置已更新，请刷新后重试");
        return settings(workspace);
    }

    public ModelRun run(LibraryScope scope, UUID id, Policy snapshot, String purpose) {
        return new ModelRun(new Context(scope.tenant(), scope.workspace(), scope.username(), scope, id, snapshot),
                purpose, catalog, usage);
    }

    public void test(UUID tenant, UUID workspace, String actor, UUID revision) {
        var snapshot = policy(workspace);
        if (!snapshot.revision().equals(revision)) throw new ResponseStatusException(CONFLICT, "配置已更新，请刷新");
        var run = new ModelRun(new Context(tenant, workspace, actor, null, UUID.randomUUID(), snapshot),
                "TEST", catalog, usage);
        try {
            var text = run.model("probe").call("Reply only with OK.");
            if (text == null || text.isBlank()) throw new IllegalStateException();
        } catch (Unavailable e) {
            throw new ResponseStatusException(TOO_MANY_REQUESTS, e.getMessage());
        } catch (ResponseStatusException denied) {
            throw denied;
        } catch (RuntimeException failed) {
            throw new ResponseStatusException(BAD_GATEWAY, "测试调用失败，请核对供应商配置、凭据及模型状态");
        }
    }
}
