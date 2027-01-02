package io.github.liqihua.groundedrun.tracing;

import io.github.liqihua.groundedrun.access.LibraryAccess;
import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.access.WorkAccess;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.NOT_FOUND;

@RestController
@RequestMapping("/chat/traces")
@Transactional(isolation = Isolation.REPEATABLE_READ)
class RunTraces {
    record Run(UUID runId, String kind, String status, Instant startedAt, Instant finishedAt, double durationMs,
               Double firstTokenMs, String model, String mode, String routeReason, String budgetReason,
               String clarificationReason, UUID parentRunId, UUID appId, Integer appVersion, Boolean appDebug,
               TraceMetrics.Usage usage, List<String> alerts) {}
    record Page(List<Run> items, boolean more, TraceMetrics.Thresholds thresholds) {}
    record Retrieval(String backend, Double embeddingMs, Double vectorMs, Double bm25Ms, Double fusionMs, Double rerankMs) {}
    record Stage(String key, String category, String name, String status, Double offsetMs, Double durationMs,
                 Integer count, boolean corrective, Retrieval retrieval) {}
    record Call(UUID id, String parentKey, String kind, String purpose, String provider, String model,
                Double offsetMs, Double durationMs, String status, String reason, Long inputTokens,
                Long outputTokens, BigDecimal inputPrice, BigDecimal outputPrice, String cost) {}
    record Detail(Run run, List<Stage> stages, List<Call> calls) {}

    private final WorkAccess work;
    private final JdbcTemplate db;
    private final TraceMetrics metrics;

    RunTraces(WorkAccess work, JdbcTemplate db, TraceMetrics metrics) {
        this.work = work;
        this.db = db;
        this.metrics = metrics;
    }

    // run_id also holds unrelated document/version identifiers. Constrain scope, owner and workload.
    private static final String LEDGER = """
            FROM groundedrun.model_usage u
            WHERE u.tenant_id=? AND u.workspace_id=? AND u.library_id=r.library_id AND u.username=r.username
              AND u.run_id=r.id AND (
                (r.kind='RAG' AND (u.purpose LIKE 'QA.%' OR u.purpose='EMBEDDING.recall'))
                OR (r.kind='AGENT' AND (u.purpose LIKE 'AGENT.%' OR u.purpose='EMBEDDING.intent'))
                OR u.purpose IN ('EMBEDDING.search','EMBEDDING.memory'))
            """;
    private static final String ROOT = """
            SELECT r.*,m.*,
              greatest(0,coalesce(CASE WHEN r.finished_at IS NOT NULL THEN r.duration_ms END,
                     extract(epoch FROM (coalesce(r.finished_at,statement_timestamp())-r.started_at))*1000)) elapsed,
              CASE WHEN r.kind='RAG' THEN EXISTS (
                SELECT FROM groundedrun.run_span s WHERE s.run_id=r.id AND s.status IN ('failed','fallback','rejected'))
              ELSE EXISTS (
                SELECT FROM groundedrun.agent_tool_call c WHERE c.run_id=r.id AND c.status<>'ok') END stage_issue
            FROM groundedrun.trace_run r CROSS JOIN LATERAL (SELECT
            """ + TraceMetrics.TOTALS + LEDGER + ") m WHERE r.library_id=? AND r.username=? ";

    private Run row(ResultSet r, int index) throws SQLException {
        var usage = TraceMetrics.usage(r);
        var flags = TraceMetrics.alerts(usage);
        String status = r.getString("status");
        if (Set.of("blocked","failed","partial","cancelled","no_tool","no_tools").contains(status)) flags.add("RUN_ERROR");
        if (r.getBoolean("stage_issue")) flags.add("STAGE_ISSUE");
        if (r.getBoolean("reported") && usage.calls() == 0) flags.add("NO_LEDGER");
        if (r.getDouble("elapsed") >= metrics.limits().slowMs()) flags.add("SLOW");
        if (new BigDecimal(usage.knownCost()).compareTo(metrics.limits().highCost()) >= 0) flags.add("HIGH_COST");
        var end = r.getTimestamp("finished_at");
        return new Run(r.getObject("id",UUID.class), r.getString("kind"), status,
                r.getTimestamp("started_at").toInstant(), end == null ? null : end.toInstant(),
                r.getDouble("elapsed"), r.getObject("first_token_ms",Double.class), r.getString("model"),
                r.getString("mode"), r.getString("route_reason"), r.getString("budget_reason"),
                r.getString("clarification_reason"), r.getObject("parent_run_id",UUID.class),
                r.getObject("app_id",UUID.class), r.getObject("app_version",Integer.class),
                r.getObject("app_debug",Boolean.class), usage, flags);
    }

    private List<Object> scopeArgs(LibraryScope scope) {
        work.fence(scope, LibraryAccess.Role.READER);
        return new ArrayList<>(List.of(scope.tenant(), scope.workspace(), scope.library(), scope.username()));
    }

    @GetMapping
    Page list(@RequestAttribute("scope") LibraryScope scope, @RequestParam(defaultValue="") String kind,
              @RequestParam(defaultValue="") String status, @RequestParam(required=false) UUID runId,
              @RequestParam(defaultValue="false") boolean alertsOnly, @RequestParam(defaultValue="1") int page,
              @RequestParam(defaultValue="20") int size) {
        if (!Set.of("", "RAG", "AGENT").contains(kind) || !status.matches("[a-z_]{0,32}") ||
                page < 1 || size < 1 || size > 50) throw new ResponseStatusException(BAD_REQUEST);
        var args = scopeArgs(scope);
        String sql = ROOT;
        if (runId != null) { sql += " AND r.id=?"; args.add(runId); }
        if (!kind.isEmpty()) { sql += " AND r.kind=?"; args.add(kind); }
        if (!status.isEmpty()) { sql += " AND r.status=?"; args.add(status); }
        if (alertsOnly) {
            sql = "SELECT * FROM (" + sql + """
                    ) t WHERE stage_issue OR status IN ('blocked','failed','partial','cancelled','no_tool','no_tools')
                    OR blocked+errors+missing+embedding_missing>0 OR (reported AND calls=0) OR elapsed>=? OR spend>=?
                    """;
            args.add(metrics.limits().slowMs());
            args.add(metrics.limits().highCost());
        }
        args.add(size+1);
        args.add((page-1L)*size);
        var found = db.query(sql + " ORDER BY started_at DESC,id DESC LIMIT ? OFFSET ?", this::row, args.toArray());
        return new Page(found.stream().limit(size).toList(), found.size()>size, metrics.limits());
    }

    @GetMapping("/{runId}")
    Detail detail(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID runId) {
        var args = scopeArgs(scope);
        args.add(runId);
        var run = db.query(ROOT + " AND r.id=?", this::row, args.toArray()).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "找不到运行"));
        var stages = run.kind.equals("RAG") ? rag(run) : agent(run);
        var calls = db.query("""
                SELECT c.* FROM groundedrun.trace_run r CROSS JOIN LATERAL (SELECT
                    u.id AS call_id,u.parent_key,u.kind,u.purpose,u.provider,u.model,u.started_at,u.status,u.reason,
                    u.input_tokens,u.output_tokens,u.input_price,u.output_price,u.cost,
                    CASE WHEN u.kind='EMBEDDING' THEN u.embedding_ms WHEN u.finished_at IS NOT NULL THEN
                      greatest(0,extract(epoch FROM (u.finished_at-u.started_at))*1000)::double precision END elapsed
                """ + LEDGER + """
                ) c WHERE r.library_id=? AND r.username=? AND r.id=? ORDER BY c.started_at,c.call_id
                """, (r,i) -> {
            var cost = r.getBigDecimal("cost");
            boolean legacyEmbedding = "EMBEDDING".equals(r.getString("kind")) && r.getObject("elapsed")==null;
            return new Call(r.getObject("call_id",UUID.class),r.getString("parent_key"),r.getString("kind"),
                    r.getString("purpose"),r.getString("provider"),r.getString("model"),
                    legacyEmbedding ? null : offset(run,r.getTimestamp("started_at").toInstant()),
                    r.getObject("elapsed",Double.class),r.getString("status"),r.getString("reason"),
                    r.getObject("input_tokens",Long.class),r.getObject("output_tokens",Long.class),
                    r.getBigDecimal("input_price"),r.getBigDecimal("output_price"),cost==null ? null : cost.toPlainString());
        }, args.toArray());
        return new Detail(run, stages, calls);
    }

    private static double offset(Run run, Instant started) {
        return Math.max(0, Duration.between(run.startedAt,started).toNanos()/1_000_000d);
    }

    private List<Stage> rag(Run run) {
        // Explicitly project numeric diagnostics. Never serialize the trace blob or stage arguments.
        return db.query("""
                SELECT s.sequence,s.stage,s.status,s.start_ms,s.duration_ms,s.step,
                    q.trace->>'backend',q.trace->>'embeddingMs',q.trace->>'vectorMs',q.trace->>'bm25Ms',
                    q.trace->>'fusionMs',q.trace#>>'{rerank,ms}',jsonb_array_length(q.hits)
                FROM groundedrun.run_span s LEFT JOIN groundedrun.chat_search q
                  ON q.run_id=s.run_id AND q.step=s.step AND s.stage='retrieval'
                WHERE s.run_id=? ORDER BY s.sequence
                """, (r,i) -> new Stage("rag:"+r.getInt(1),"RAG",r.getString(2),r.getString(3),r.getDouble(4),
                r.getDouble(5),r.getObject(13,Integer.class),false,r.getString(7)==null ? null :
                new Retrieval(r.getString(7),number(r,8),number(r,9),number(r,10),number(r,11),number(r,12))), run.runId);
    }

    private static Double number(ResultSet r,int column) throws SQLException {
        return r.getString(column)==null ? null : Double.valueOf(r.getString(column));
    }

    private List<Stage> agent(Run run) {
        var stages = new ArrayList<Stage>();
        db.query("""
                SELECT a.routed_at,a.skill_started_at,a.skill_ms,
                  (SELECT string_agg(s.name||' v'||v.version||' ('||u.reason||')',', ' ORDER BY u.position)
                   FROM groundedrun.agent_skill_use u JOIN groundedrun.skill_version v ON v.id=u.version_id
                   JOIN groundedrun.skill s ON s.id=v.skill_id AND s.library_id=a.library_id WHERE u.run_id=a.id) skills
                FROM groundedrun.agent_run a WHERE a.id=?
                """, r -> {
            if (r.getTimestamp(1)!=null) stages.add(new Stage("route","AGENT",run.mode,"ok",0d,
                    offset(run,r.getTimestamp(1).toInstant()),null,false,null));
            String skills = r.getString(4);
            if (r.getTimestamp(2)!=null || skills!=null) {
                Double start = r.getTimestamp(2)==null ? null : offset(run,r.getTimestamp(2).toInstant());
                stages.add(new Stage("skills","SKILL",skills,skills==null?"skipped":"ok",start,
                        r.getObject(3,Double.class),null,false,null));
            }
        },run.runId);
        stages.addAll(db.query("""
                SELECT sequence,tool,status,duration_ms,result_count,corrective,created_at,mcp_provider,mcp_tool
                FROM groundedrun.agent_tool_call WHERE run_id=? ORDER BY sequence
                """, (r,i) -> {
            String name = r.getString(2);
            boolean remote = name.startsWith("mcp_");
            if (r.getString(8)!=null) name = r.getString(8)+" / "+r.getString(9);
            double ms = r.getDouble(4);
            return new Stage("tool:"+r.getInt(1),remote?"MCP":"TOOL",name,r.getString(3),
                    Math.max(0,offset(run,r.getTimestamp(7).toInstant())-ms),ms,r.getInt(5),r.getBoolean(6),null);
        },run.runId));
        return stages;
    }
}
