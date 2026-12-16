package io.github.liqihua.groundedrun.evaluation;

import io.github.liqihua.groundedrun.access.LibraryScope;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

@RestController
class QualityDashboard {
    record Totals(long total, long answered, long insufficient, long failed, long rated, long helpful,
                  long searched, long hit, long fallback, Long inputTokens, Long outputTokens,
                  Double averageMs, Double p95Ms) {}
    record Day(LocalDate day, long total, long answered, long insufficient, long failed,
               long helpful, long unhelpful, Long tokens) {}
    record Bucket(String name, long count) {}
    record Slow(UUID runId, String question, String model, double durationMs) {}
    record Dashboard(LocalDate from, LocalDate to, Totals totals, List<Day> trend,
                     List<Bucket> failures, List<Bucket> reasons, List<Slow> slow) {}

    private final JdbcTemplate db;
    QualityDashboard(JdbcTemplate db) {
        this.db = db;
    }

    private static final String BASE = """
            WITH runs AS (
                SELECT id,question,model,status,created_at,duration_ms,input_tokens,output_tokens,rating,reason
                FROM groundedrun.personal_run WHERE library_id=? AND username=? AND created_at>=?
                    AND created_at<? AND status<>'running'
            )
            """;

    @GetMapping("/chat/quality/dashboard")
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Dashboard read(@RequestAttribute("scope") LibraryScope scope, @RequestParam(defaultValue="7") int days) {
        if (days<1 || days>90) throw Examples.bad("统计天数应为 1 到 90 天");
        var zone = ZoneId.of("Asia/Shanghai");
        LocalDate today = LocalDate.now(zone);
        LocalDate start = today.minusDays(days-1);
        OffsetDateTime first = start.atStartOfDay(zone).toOffsetDateTime();
        var args = new Object[]{scope.library(),scope.username(),first,today.plusDays(1).atStartOfDay(zone).toOffsetDateTime()};
        var totals = db.queryForObject(BASE + """
                SELECT count(*) total, count(*) FILTER(WHERE status='completed') answered,
                    count(*) FILTER(WHERE status='insufficient') insufficient, count(*) FILTER(WHERE status='failed') failed,
                    count(rating) rated, count(*) FILTER(WHERE rating='helpful') helpful,
                    count(*) FILTER(WHERE EXISTS (SELECT 1 FROM groundedrun.chat_search s WHERE s.run_id=r.id)) searched,
                    count(*) FILTER(WHERE EXISTS (SELECT 1 FROM groundedrun.chat_search s WHERE s.run_id=r.id
                        AND jsonb_array_length(s.hits)>0)) hit,
                    count(*) FILTER(WHERE EXISTS (SELECT 1 FROM groundedrun.run_span p WHERE p.run_id=r.id
                        AND p.status='fallback')) fallback,
                    sum(input_tokens) input_tokens,sum(output_tokens) output_tokens,
                    avg(duration_ms) average_ms, percentile_disc(0.95) WITHIN GROUP (ORDER BY duration_ms) p95_ms
                FROM runs r
                """, DataClassRowMapper.newInstance(Totals.class),args);
        var trend = db.query(BASE + """
                SELECT day::date AS day, count(r.id) total, count(*) FILTER(WHERE status='completed') answered,
                    count(*) FILTER(WHERE status='insufficient') insufficient, count(*) FILTER(WHERE status='failed') failed,
                    count(*) FILTER(WHERE rating='helpful') helpful, count(*) FILTER(WHERE rating='unhelpful') unhelpful,
                    CASE WHEN count(input_tokens)+count(output_tokens)>0
                         THEN coalesce(sum(input_tokens),0)+coalesce(sum(output_tokens),0) END AS tokens
                FROM generate_series(?::date,?::date,interval '1 day') day
                LEFT JOIN runs r ON (r.created_at AT TIME ZONE 'Asia/Shanghai')::date=day::date GROUP BY 1 ORDER BY 1
                """,DataClassRowMapper.newInstance(Day.class),args[0],args[1],args[2],args[3],start,today);
        var failures = db.query(BASE + """
                SELECT coalesce((SELECT stage FROM groundedrun.run_span p WHERE p.run_id=r.id AND p.status='failed'
                    ORDER BY sequence DESC LIMIT 1),'other') AS name, count(*) AS count FROM runs r
                WHERE status='failed' GROUP BY 1 ORDER BY 2 DESC
                """,DataClassRowMapper.newInstance(Bucket.class),args);
        var reasons = db.query(BASE + """
                SELECT reason AS name,count(*) AS count FROM runs WHERE rating='unhelpful' GROUP BY 1 ORDER BY 2 DESC
                """,DataClassRowMapper.newInstance(Bucket.class),args);
        var slow = db.query(BASE + """
                SELECT id AS run_id, question,model,duration_ms FROM runs WHERE duration_ms IS NOT NULL
                ORDER BY duration_ms DESC,id LIMIT 10
                """,DataClassRowMapper.newInstance(Slow.class),args);
        return new Dashboard(start,today,totals,trend,failures,reasons,slow);
    }
}
