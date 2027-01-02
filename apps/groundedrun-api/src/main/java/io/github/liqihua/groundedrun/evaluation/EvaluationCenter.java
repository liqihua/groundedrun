package io.github.liqihua.groundedrun.evaluation;

import io.github.liqihua.groundedrun.access.LibraryAccess;
import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.access.WorkAccess;
import io.github.liqihua.groundedrun.agent.AgentBenchmark;
import io.github.liqihua.groundedrun.tracing.TraceMetrics;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.*;

import static io.github.liqihua.groundedrun.evaluation.BenchmarkMetrics.*;
import static io.github.liqihua.groundedrun.evaluation.Examples.*;

@RestController
@RequestMapping("/chat/evaluation/jobs/{job}")
@Transactional(isolation=Isolation.REPEATABLE_READ)
class EvaluationCenter {
    record Center(List<Side> sides, List<Row> rows, List<AgentBenchmark.Sample> tasks, boolean complete) {}
    record Judgment(Integer revision, Boolean correct, List<Boolean> supported, String note) {}
    private final JdbcTemplate db;
    private final EvaluationJobs jobs;
    private final WorkAccess work;
    private final ObjectMapper json;

    EvaluationCenter(JdbcTemplate db, EvaluationJobs jobs, WorkAccess work, ObjectMapper json) {
        this.db=db;
        this.jobs=jobs;
        this.work=work;
        this.json=json;
    }

    // Both sources expose only completed, visible samples of the scoped job. Never join on run_id alone.
    private static final String CHARGES = """
            LEFT JOIN LATERAL (SELECT
            """ + TraceMetrics.TOTALS + """
                FROM groundedrun.model_usage u
                WHERE u.run_id=e.run_id AND u.tenant_id=? AND u.workspace_id=? AND u.library_id=? AND u.username=?
                  AND (u.purpose LIKE 'EVALUATION.%' OR u.purpose IN ('EMBEDDING.search','EMBEDDING.recall','EMBEDDING.intent'))
            ) m ON true
            """;
    private static final String RAG = """
            SELECT e.position,e.strategy,e.assisted,e.case_id,e.run_id,r.status,e.score->>'fallback' AS fallback,
                   e.payload->>'abstain' AS abstain,jsonb_array_length(e.payload->'expectedChunkIds')>0 AS labeled,
                   jsonb_array_length(r.citations) AS refs,p.proof,v.*,m.*
            FROM groundedrun.visible_result e JOIN groundedrun.chat_run r ON r.id=e.run_id
            LEFT JOIN groundedrun.evaluation_proof p ON p.job_id=e.job_id AND p.position=e.position
            LEFT JOIN LATERAL (
                SELECT revision,correct,supported,note,reviewed_at FROM groundedrun.evaluation_review
                WHERE job_id=e.job_id AND position=e.position ORDER BY revision DESC LIMIT 1
            ) v ON true
            """ + CHARGES + """
            WHERE e.job_id=? AND e.library_id=? AND e.username=? AND e.score IS NOT NULL ORDER BY e.position
            """;
    private static final String AGENT = """
            SELECT e.position,e.strategy,e.payload,e.run_id,e.grade,r.status,m.*
            FROM groundedrun.evaluation_agent_case e JOIN groundedrun.agent_run r ON r.id=e.run_id AND r.evaluation
            """ + CHARGES + """
            WHERE e.job_id=? AND r.library_id=? AND r.username=? ORDER BY e.position
            """;

    private EvaluationJobs.Job header(LibraryScope scope, UUID id) {
        return jobs.jobs(scope,id).stream().findFirst().orElseThrow(Examples::missing);
    }

    private List<Row> rows(LibraryScope scope, EvaluationJobs.Job job) {
        boolean agent = job.strategies().contains("auto");
        return db.query(agent ? AGENT : RAG, (r,i) -> {
            int position = r.getInt("position");
            String strategy = r.getString("strategy");
            UUID runId = r.getObject("run_id",UUID.class);
            var usage = TraceMetrics.usage(r);
            String status = r.getString("status");
            if (agent) return new Row(position,strategy,null,runId,status,false,false,false,null,0,null,
                    json.readValue(r.getString("payload"),AgentBenchmark.Sample.class),
                    json.readValue(r.getString("grade"),AgentBenchmark.Grade.class),usage);
            String proof = r.getString("proof");
            var review = r.getObject("revision")==null ? null : new Review(r.getInt("revision"),r.getBoolean("correct"),
                    Arrays.asList(json.readValue(r.getString("supported"),Boolean[].class)),
                    r.getString("note"),r.getObject("reviewed_at", OffsetDateTime.class));
            return new Row(position,strategy+(r.getBoolean("assisted")?"+experience":""),
                    r.getObject("case_id",UUID.class),runId,status,r.getBoolean("fallback"),r.getBoolean("abstain"),
                    r.getBoolean("labeled"),proof==null?null:json.readValue(proof,EvidenceScore.class),r.getInt("refs"),
                    review,null,null,usage);
        },scope.tenant(),scope.workspace(),scope.library(),scope.username(),job.id(),scope.library(),scope.username());
    }

    @GetMapping("/center")
    Center center(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID job) {
        work.fence(scope, LibraryAccess.Role.READER);
        var header = header(scope,job);
        var rows = rows(scope,header);
        var arms = new LinkedHashMap<String,List<Row>>();
        for (String strategy : header.strategies()) {
            arms.put(strategy,new ArrayList<>());
            if (header.experienceThreshold()!=null) arms.put(strategy+"+experience",new ArrayList<>());
        }
        rows.forEach(row -> arms.get(row.arm()).add(row));
        var sides = arms.entrySet().stream().filter(e -> !e.getValue().isEmpty())
                .map(e -> side(e.getKey(),e.getValue())).toList();
        var tasks = db.query("""
                SELECT payload FROM groundedrun.evaluation_agent_case
                WHERE job_id=? AND strategy='auto' ORDER BY sample
                """, (r,i) -> json.readValue(r.getString(1),AgentBenchmark.Sample.class),job);
        return new Center(sides,rows,tasks,"completed".equals(header.status()) && rows.size()==header.total());
    }

    @GetMapping("/reviews/{position}")
    List<Review> history(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID job,
                         @PathVariable int position) {
        work.fence(scope, LibraryAccess.Role.READER);
        if (db.queryForList("""
                SELECT 1 FROM groundedrun.visible_result WHERE job_id=? AND position=? AND library_id=? AND username=?
                """,Integer.class,job,position,scope.library(),scope.username()).isEmpty()) throw missing();
        return db.query("""
                SELECT revision,correct,supported,note,reviewed_at FROM groundedrun.evaluation_review
                WHERE job_id=? AND position=? ORDER BY revision DESC LIMIT 20
                """, (r,i) -> new Review(r.getInt(1),r.getBoolean(2),
                Arrays.asList(json.readValue(r.getString(3),Boolean[].class)),r.getString(4),
                r.getObject(5,OffsetDateTime.class)),job,position);
    }

    @PutMapping("/reviews/{position}")
    @Transactional
    Review review(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID job,
                  @PathVariable int position, @RequestBody Judgment input) {
        work.fence(scope, LibraryAccess.Role.READER);
        var refs = db.queryForList("""
                SELECT jsonb_array_length(r.citations)
                FROM groundedrun.visible_result e JOIN groundedrun.chat_run r ON r.id=e.run_id
                WHERE e.job_id=? AND e.position=? AND e.library_id=? AND e.username=?
                  AND r.status='completed' AND e.payload->>'abstain'='false' AND e.score IS NOT NULL
                """,Integer.class,job,position,scope.library(),scope.username()).stream().findFirst()
                .orElseThrow(Examples::missing);
        if (input.revision()==null || input.revision()<0 || input.correct()==null || input.supported()==null
                || input.supported().size()!=refs || input.supported().stream().anyMatch(Objects::isNull))
            throw bad("请判断答案正确性和每条实际引用的支撑情况");
        String note = text(input.note(),1000,"复核理由");
        var inserted = db.query("""
                INSERT INTO groundedrun.evaluation_review(job_id,position,revision,correct,supported,note)
                SELECT ?,?,latest+1,?,?::jsonb,? FROM (
                    SELECT coalesce(max(revision),0) latest FROM groundedrun.evaluation_review WHERE job_id=? AND position=?
                ) v WHERE latest=? ON CONFLICT DO NOTHING RETURNING revision,reviewed_at
                """, (r,i) -> new Review(r.getInt(1),input.correct(),input.supported(),note,
                r.getObject(2,OffsetDateTime.class)), job,position,input.correct(),json.writeValueAsString(input.supported()),
                note,job,position,input.revision());
        return inserted.stream().findFirst().orElseThrow(() -> conflict("复核已更新，请刷新后重试"));
    }

    @PostMapping("/compare")
    Regression.Result compare(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID job,
                              @RequestBody Regression.Request request) {
        request.validate();
        work.fence(scope, LibraryAccess.Role.READER);
        var candidate = header(scope,job);
        var baseline = header(scope,request.baselineJob());
        boolean same = job.equals(baseline.id());
        if (same && request.candidate().equals(request.baseline())) throw bad("请选择不同的对照组");
        if (!baseline.datasetId().equals(candidate.datasetId()) || !Boolean.TRUE.equals(db.queryForObject("""
                SELECT a.corpus=b.corpus FROM groundedrun.evaluation_job a, groundedrun.evaluation_job b
                WHERE a.id=? AND b.id=?
                """, Boolean.class,job,baseline.id()))) throw conflict("数据集或知识库版本不同，无法配对");
        var after = rows(scope,candidate);
        var before = same ? after : rows(scope,baseline);
        if (!candidate.status().equals("completed") || !baseline.status().equals("completed")
                || before.size()!=baseline.total() || after.size()!=candidate.total())
            throw conflict("任务未完成或部分结果已不可访问");
        return Regression.compare(request,
                before.stream().filter(r -> r.arm().equals(request.baseline())).toList(),
                after.stream().filter(r -> r.arm().equals(request.candidate())).toList());
    }
}
