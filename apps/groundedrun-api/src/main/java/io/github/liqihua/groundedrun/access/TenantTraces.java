package io.github.liqihua.groundedrun.access;

import io.github.liqihua.groundedrun.tracing.TraceMetrics;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.*;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

/** Tenant-wide operational aggregates. No user, library, application, run or provider details. */
@RestController
@RequestMapping("/tenants/{tenantId}/traces")
class TenantTraces {
    record Stats(UUID workspaceId, String name, boolean archived, long runs, long finished, long failures,
                 long partial, long slow, Double p95Ms, TraceMetrics.Usage usage, BigDecimal costLimit,
                 List<String> alerts) {}
    record Group(String purpose, TraceMetrics.Usage usage) {}
    record Report(String month, TraceMetrics.Thresholds thresholds, Stats totals, List<Stats> workspaces,
                  List<Group> workloads) {}

    private final JdbcTemplate db;
    private final TenantAccess access;
    private final TraceMetrics metrics;

    TenantTraces(JdbcTemplate db, TenantAccess access, TraceMetrics metrics) {
        this.db = db;
        this.access = access;
        this.metrics = metrics;
    }

    // Runs use their start month. Billing uses the call's own UTC month, including calls that
    // do not belong to a personal trace (e.g. evaluations, model probes, document indexing).
    private static final String SUMMARY = """
            WITH spaces AS (
              SELECT w.id,w.name,w.archived,m.cost_limit FROM groundedrun.workspace w
              JOIN groundedrun.workspace_model m ON m.workspace_id=w.id WHERE w.tenant_id=?
            ), roots AS (
              SELECT l.workspace_id,r.status,r.finished_at,
                     greatest(0,coalesce(CASE WHEN r.finished_at IS NOT NULL THEN r.duration_ms END,
                     extract(epoch FROM
                         (coalesce(r.finished_at,statement_timestamp())-r.started_at))*1000)) elapsed
              FROM groundedrun.trace_run r JOIN groundedrun.library l ON l.id=r.library_id
              JOIN spaces w ON w.id=l.workspace_id WHERE r.started_at>=? AND r.started_at<?
            ), runs AS (
              SELECT workspace_id,count(*) runs,count(finished_at) finished,
                     count(*) FILTER (WHERE status IN ('failed','blocked','no_tool','no_tools')) failures,
                     count(*) FILTER (WHERE status IN ('partial','cancelled')) partial,
                     count(*) FILTER (WHERE elapsed>=?) slow,
                     percentile_cont(0.95) WITHIN GROUP (ORDER BY elapsed)
                         FILTER (WHERE finished_at IS NOT NULL) p95
              FROM roots GROUP BY GROUPING SETS ((workspace_id),())
            ), charges AS (
              SELECT workspace_id,
            """ + TraceMetrics.TOTALS + """
              FROM groundedrun.model_usage
              WHERE tenant_id=? AND started_at>=? AND started_at<?
              GROUP BY GROUPING SETS ((workspace_id),())
            ), levels AS (
              SELECT * FROM spaces UNION ALL SELECT NULL,NULL,false,NULL
            )
            SELECT w.id,w.name,w.archived,w.cost_limit,r.runs,r.finished,r.failures,r.partial,r.slow,r.p95,c.*
            FROM levels w LEFT JOIN runs r ON r.workspace_id IS NOT DISTINCT FROM w.id
            LEFT JOIN charges c ON c.workspace_id IS NOT DISTINCT FROM w.id
            ORDER BY w.id IS NOT NULL,c.spend DESC NULLS LAST,w.name,w.id
            """;

    @GetMapping
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    Report report(@PathVariable UUID tenantId, @RequestAttribute("account") String actor,
                  @RequestParam(required=false) YearMonth month) {
        if (db.queryForList("SELECT id FROM groundedrun.tenant WHERE id=? AND active FOR SHARE",
                UUID.class,tenantId).isEmpty()) throw TenantAccess.missing();
        access.requireAdmin(tenantId,actor);
        var now = YearMonth.now(ZoneOffset.UTC);
        var selected = month == null ? now : month;
        if (selected.getYear()<2000 || selected.getYear()>9999) throw new ResponseStatusException(BAD_REQUEST);
        var start = selected.atDay(1).atStartOfDay().atOffset(ZoneOffset.UTC);
        var end = start.plusMonths(1);
        var rows = db.query(SUMMARY, (r,i) -> {
            var usage = TraceMetrics.usage(r);
            long finished = r.getLong("finished");
            long failed = r.getLong("failures");
            var limit = now.equals(selected) ? r.getBigDecimal("cost_limit") : null;
            var flags = TraceMetrics.alerts(usage);
            if (r.getLong("slow") > 0) flags.add("SLOW");
            if (finished > 0 && failed * 100 >= finished * metrics.limits().failurePercent()) flags.add("FAILURE_RATE");
            if (limit != null && new BigDecimal(usage.knownCost()).compareTo(limit.multiply(new BigDecimal("0.8"))) >= 0)
                flags.add("BUDGET_80");
            return new Stats(r.getObject("id",UUID.class),r.getString("name"),r.getBoolean("archived"),
                    r.getLong("runs"),finished,failed,r.getLong("partial"),r.getLong("slow"),r.getObject("p95",Double.class),
                    usage,limit,flags);
        },tenantId,start,end,metrics.limits().slowMs(),tenantId,start,end);
        var groups = db.query("SELECT split_part(purpose,'.',1) workload," + TraceMetrics.TOTALS + """
                FROM groundedrun.model_usage WHERE tenant_id=? AND started_at>=? AND started_at<?
                GROUP BY 1 ORDER BY spend DESC NULLS LAST,1
                """, (r,i) -> new Group(r.getString("workload"),TraceMetrics.usage(r)), tenantId,start,end);
        return new Report(selected.toString(),metrics.limits(),rows.getFirst(),rows.subList(1,rows.size()),groups);
    }
}
