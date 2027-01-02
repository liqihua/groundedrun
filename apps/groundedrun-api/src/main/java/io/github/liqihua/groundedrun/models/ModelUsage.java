package io.github.liqihua.groundedrun.models;

import io.github.liqihua.groundedrun.access.LibraryAccess;
import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.access.WorkAccess;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.*;
import java.util.List;
import java.util.UUID;
import static org.springframework.http.HttpStatus.NOT_FOUND;

/** Admission commits before inference. Never keep a row lock or a JDBC connection across provider I/O. */
@Service
public class ModelUsage {
    public record Totals(long calls, long blocked, long running, long missing, long failed, long inputTokens,
                         long outputTokens, BigDecimal cost) {}
    public record Breakdown(String provider, String model, String purpose, long calls, long missing,
                            long inputTokens, long outputTokens, BigDecimal cost) {}
    public record Event(Instant startedAt, String provider, String model, String purpose, String status,
                        String reason, Long inputTokens, Long outputTokens, BigDecimal inputPrice,
                        BigDecimal outputPrice, BigDecimal cost) {}
    public record Report(String month, Totals totals, List<Breakdown> groups, List<Event> recent) {}

    private final WorkAccess work;
    private final JdbcTemplate db;
    private final TransactionTemplate separate;

    ModelUsage(WorkAccess work, JdbcTemplate db, PlatformTransactionManager transactions) {
        this.work = work;
        this.db = db;
        separate = new TransactionTemplate(transactions);
        separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    private static final String RANGE = " FROM groundedrun.model_usage WHERE tenant_id=? AND workspace_id=? "
            + "AND started_at>=? AND started_at<? ";
    private static final String METRICS = """
            count(*) FILTER (WHERE status<>'BLOCKED') AS calls,
            count(*) FILTER (WHERE status NOT IN ('BLOCKED','RUNNING') AND cost IS NULL) AS missing,
            coalesce(sum(input_tokens),0) AS inputs,coalesce(sum(output_tokens),0) AS outputs,
            coalesce(sum(cost),0) AS spend
            """;

    private Object[] range(UUID tenant, UUID workspace, YearMonth month) {
        return new Object[]{tenant, workspace, month.atDay(1).atStartOfDay().atOffset(ZoneOffset.UTC),
                month.plusMonths(1).atDay(1).atStartOfDay().atOffset(ZoneOffset.UTC)};
    }

    private Totals totals(Object[] range) {
        return db.queryForObject("""
                SELECT count(*) FILTER (WHERE status='BLOCKED'),count(*) FILTER (WHERE status='RUNNING'),
                       count(*) FILTER (WHERE status IN ('FAILED','CANCELLED','INTERRUPTED')),
                """ + METRICS + RANGE + "AND kind='CHAT'", (r,i) -> new Totals(r.getLong("calls"),
                r.getLong(1),r.getLong(2),r.getLong("missing"),r.getLong(3),
                r.getLong("inputs"),r.getLong("outputs"),r.getBigDecimal("spend")), range);
    }

    public Report report(UUID tenant, UUID workspace, YearMonth month) {
        var range = range(tenant, workspace, month);
        var groups = db.query("SELECT provider,model,purpose," + METRICS + RANGE + """
                AND status<>'BLOCKED' GROUP BY provider,model,purpose ORDER BY provider,model,purpose
                """, (r,i) -> new Breakdown(r.getString(1), r.getString(2), r.getString(3),r.getLong("calls"),
                r.getLong("missing"),r.getLong("inputs"),r.getLong("outputs"),r.getBigDecimal("spend")),range);
        // Workspace administrators get operational metadata, never private questions, users or run links.
        var events = db.query("""
                SELECT started_at,provider,model,purpose,status,reason,input_tokens,output_tokens,input_price,output_price,cost
                """ + RANGE + "ORDER BY started_at DESC,id DESC LIMIT 50", (r,i) -> new Event(
                r.getTimestamp(1).toInstant(),r.getString(2),r.getString(3),r.getString(4),r.getString(5),
                r.getString(6),r.getObject(7,Long.class),r.getObject(8,Long.class),r.getBigDecimal(9),
                r.getBigDecimal(10),r.getBigDecimal(11)), range);
        return new Report(month.toString(), totals(range), groups, events);
    }

    static String reason(WorkspaceModels.Policy policy, Totals used) {
        if (!policy.enabled()) return "模型服务已停用";
        if (policy.callLimit() != null && used.calls >= policy.callLimit()) return "本月模型调用次数已达上限";
        if (policy.tokenLimit() == null && policy.costLimit() == null) return null;
        if (used.running > 0) return "当前有模型用量待结算，请稍后重试";
        if (used.missing > 0) return "本月存在缺失用量，请联系空间管理员核对预算";
        if (policy.tokenLimit() != null && used.inputTokens + used.outputTokens >= policy.tokenLimit())
            return "本月 Token 已达上限";
        if (policy.costLimit() != null && used.cost.compareTo(policy.costLimit()) >= 0) return "本月模型费用已达上限";
        return null;
    }

    UUID begin(WorkspaceModels.Context c, String purpose, String parentKey) {
        var id = UUID.randomUUID();
        String reason = separate.execute(tx -> {
            if (c.scope() != null) work.fence(c.scope(), LibraryAccess.Role.READER);
            else requireTester(c);
            var revision = db.queryForObject("""
                    SELECT revision FROM groundedrun.workspace_model WHERE tenant_id=? AND workspace_id=? FOR UPDATE
                    """, UUID.class, c.tenant(), c.workspace());
            var policy = c.policy();
            var now = OffsetDateTime.now(ZoneOffset.UTC);
            String rejected = "模型配置已变更，请重新发起任务";
            if (policy.revision().equals(revision)) {
                boolean limited = policy.callLimit()!=null || policy.tokenLimit()!=null || policy.costLimit()!=null;
                rejected = reason(policy, limited ? totals(range(c.tenant(),c.workspace(),YearMonth.from(now))) : null);
            }
            db.update("""
                    INSERT INTO groundedrun.model_usage(id,tenant_id,workspace_id,username,library_id,run_id,revision,
                        kind,purpose,provider,model,started_at,status,reason,input_price,output_price,parent_key)
                    VALUES(?,?,?,?,?,?,?,'CHAT',?,?,?,?,?,?,?,?,?)
                    """, id,c.tenant(),c.workspace(),c.actor(),c.scope()==null ? null : c.scope().library(),c.runId(),
                    policy.revision(),purpose,policy.provider(),policy.model(),now,rejected==null ? "RUNNING" : "BLOCKED",
                    rejected,policy.inputPrice(),policy.outputPrice(),parentKey);
            return rejected;
        });
        if (reason != null) throw new WorkspaceModels.Unavailable(reason);
        return id;
    }

    private void requireTester(WorkspaceModels.Context c) {
        if (db.queryForList("SELECT id FROM groundedrun.tenant WHERE id=? AND active FOR SHARE",
                UUID.class, c.tenant()).isEmpty() || !Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT FROM groundedrun.workspace_member m JOIN groundedrun.workspace w ON w.id=m.workspace_id
                    WHERE m.tenant_id=? AND w.id=? AND NOT w.archived AND m.username=? AND m.role='WORKSPACE_ADMIN')
                """, Boolean.class,c.tenant(),c.workspace(),c.actor()))) throw new ResponseStatusException(NOT_FOUND);
    }

    void finish(UUID id, String status, Integer input, Integer output) {
        separate.executeWithoutResult(tx -> db.update("""
                UPDATE groundedrun.model_usage SET status=?,input_tokens=?,output_tokens=?,finished_at=clock_timestamp()
                WHERE id=? AND status='RUNNING'
                """, status,input,output,id));
    }

    public void embedding(LibraryScope scope, UUID run, String purpose, String model, Integer input, String status,
                          String parentKey, OffsetDateTime started, double durationMs) {
        db.update("""
                INSERT INTO groundedrun.model_usage(id,tenant_id,workspace_id,username,library_id,run_id,
                    kind,purpose,provider,model,status,finished_at,input_price,output_price,input_tokens,output_tokens,
                    parent_key,started_at,embedding_ms)
                VALUES(gen_random_uuid(),?,?,?,?,?,'EMBEDDING',?,'onnx',?,?,clock_timestamp(),0,0,?,0,?,?,?)
                """, scope.tenant(),scope.workspace(),scope.username(),scope.library(),run,purpose,model,status,input,parentKey,started,durationMs);
    }

    @Scheduled(fixedDelay=60000)
    void interrupted() {
        db.update("""
                UPDATE groundedrun.model_usage SET status='INTERRUPTED',finished_at=now()
                WHERE status='RUNNING' AND started_at < now()-interval '15 minutes'
                """);
    }
}
