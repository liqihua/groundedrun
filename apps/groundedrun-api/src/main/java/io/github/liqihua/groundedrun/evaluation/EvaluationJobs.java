package io.github.liqihua.groundedrun.evaluation;

import io.github.liqihua.groundedrun.models.WorkspaceModels;
import io.github.liqihua.groundedrun.agent.AgentBenchmark;
import io.github.liqihua.groundedrun.access.WorkAccess;
import io.github.liqihua.groundedrun.access.LibraryAccess;

import io.github.liqihua.groundedrun.access.LibraryScope;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

import java.time.OffsetDateTime;
import java.util.*;

import static io.github.liqihua.groundedrun.evaluation.Examples.*;

@RestController
@RequestMapping("/chat/evaluation/jobs")
class EvaluationJobs {
    static final Set<String> STRATEGIES = Set.of("hybrid", "rerank", "rewrite", "rewrite_rerank");
    record Start(UUID datasetId, List<String> strategies, Boolean compareExperience, List<AgentBenchmark.Sample> agentTasks) {}
    record Job(UUID id, UUID datasetId, String name, String status, String message, String backend, String model,
               int total, int done, List<String> strategies, OffsetDateTime createdAt, OffsetDateTime finishedAt,
               Double experienceThreshold, int experienceCount) {}
    record Result(int position, UUID caseId, String strategy, Example example, UUID runId, String answer,
                  Scoring.Score score, boolean assisted, int experienceHits, Integer inputTokens, Integer outputTokens) {
        Long tokens() {
            return inputTokens == null || outputTokens == null ? null : (long)inputTokens + outputTokens;
        }
    }
    record Report(Job job, List<Scoring.Summary> summaries, List<Result> results, List<ExperienceComparison> comparisons) {}

    private final AgentBenchmark benchmark;
    private final Examples examples;
    private final EvaluationExperiences experiences;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final WorkspaceModels models;
    private final WorkAccess work;

    EvaluationJobs(WorkAccess work, Examples examples, EvaluationExperiences experiences, JdbcTemplate db, ObjectMapper json,
                   WorkspaceModels models, AgentBenchmark benchmark) {
        this.benchmark = benchmark;
        this.work = work;
        this.examples = examples;
        this.experiences = experiences;
        this.db = db;
        this.json = json;
        this.models = models;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Transactional
    public Map<String,UUID> create(@RequestAttribute("scope") LibraryScope scope, @RequestBody Start start) {
        boolean agent = start.agentTasks() != null;
        if (agent && (Boolean.TRUE.equals(start.compareExperience()) ||
                start.strategies() != null && !start.strategies().isEmpty())) throw bad("请将 Agent 评测与问答策略分开运行");
        var tasks = agent ? benchmark.validate(scope, start.agentTasks()) : List.<AgentBenchmark.Sample>of();
        var strategies = agent ? List.of("auto","economy") : start.strategies();
        if (!agent && (strategies == null || strategies.isEmpty() || strategies.stream().anyMatch(s -> s == null || !STRATEGIES.contains(s))
                || strategies.size() != new HashSet<>(strategies).size())) throw bad("请选择不重复的评测策略");
        String name = examples.dataset(scope, start.datasetId(), true);
        Corpus corpus = examples.corpus(scope);
        var cases = agent ? List.<Item>of() : examples.list(scope, start.datasetId());
        if (!agent && cases.isEmpty()) throw bad("请先添加可访问的样例");
        if (cases.stream().anyMatch(Item::stale)) throw conflict("预期片段已下架或版本已变化，请重新标注");
        boolean compare = Boolean.TRUE.equals(start.compareExperience());
        work.fence(scope, LibraryAccess.Role.READER);
        var policy = models.policy(scope.workspace());
        UUID id = UUID.randomUUID();
        try {
            db.update("""
                    INSERT INTO groundedrun.evaluation_job(id,dataset_id,name,strategies,backend,corpus,model,model_revision,total,experience_threshold,work_scope)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?::jsonb)
                    """, id, start.datasetId(), name, String.join(",",strategies), corpus.backend(),
                    corpus.fingerprint(), policy.model(), policy.revision(), agent ? tasks.size()*2 : cases.size()*strategies.size()*(compare ? 2 : 1),
                    compare ? experiences.threshold() : null, work.encode(scope));
        } catch (DuplicateKeyException busy) {
            throw conflict("此数据集已有任务在执行");
        }
        List<Object[]> rows = new ArrayList<>();
        if (agent) {
            for (int i=0; i<tasks.size(); i++) {
                for (String strategy : i%2==0 ? strategies : strategies.reversed()) {
                    rows.add(new Object[]{id,rows.size()+1,i+1,strategy,json.writeValueAsString(tasks.get(i))});
                }
            }
            db.batchUpdate("""
                    INSERT INTO groundedrun.evaluation_agent_case(job_id,position,sample,strategy,payload) VALUES(?,?,?,?,?::jsonb)
                    """, rows);
            return Map.of("id",id);
        }
        // Alternate order per case to spread the first-call warm-up cost across the two arms.
        for (int n=0; n<cases.size(); n++) {
            boolean assistedFirst = compare && n%2 == 1;
            for (String strategy : strategies) {
                UUID item = cases.get(n).id();
                rows.add(new Object[]{id, rows.size()+1, item, strategy, assistedFirst});
                if (compare) rows.add(new Object[]{id, rows.size()+1, item, strategy, !assistedFirst});
            }
        }
        db.batchUpdate("""
                INSERT INTO groundedrun.evaluation_result(job_id,position,case_id,strategy,assisted) VALUES (?,?,?,?,?)
                """, rows);
        if (compare) experiences.pin(id, scope, corpus.backend());
        return Map.of("id", id);
    }

    @GetMapping
    List<Job> list(@RequestAttribute("scope") LibraryScope scope) {
        return jobs(scope, null);
    }

    List<Job> jobs(LibraryScope scope, UUID job) {
        return db.query("""
                SELECT j.*, (SELECT count(*) FROM groundedrun.evaluation_result e
                             WHERE e.job_id=j.id AND score IS NOT NULL) +
                       (SELECT count(*) FROM groundedrun.evaluation_agent_case a
                        WHERE a.job_id=j.id AND a.grade IS NOT NULL) AS done,
                       (SELECT count(*) FROM groundedrun.evaluation_experience p WHERE p.job_id=j.id) AS experience_count
                FROM groundedrun.evaluation_job j JOIN groundedrun.evaluation_dataset d ON d.id=j.dataset_id
                WHERE d.library_id=? AND d.username=? AND (?::uuid IS NULL OR j.id=?)
                ORDER BY j.created_at DESC LIMIT 100
                """, (r,i) -> new Job(r.getObject("id",UUID.class),r.getObject("dataset_id",UUID.class),r.getString("name"),
                r.getString("status"),r.getString("message"),r.getString("backend"),r.getString("model"),
                r.getInt("total"),r.getInt("done"),List.of(r.getString("strategies").split(",")),
                r.getObject("created_at",OffsetDateTime.class),r.getObject("finished_at",OffsetDateTime.class),
                r.getObject("experience_threshold",Double.class),r.getInt("experience_count")),
                scope.library(), scope.username(), job, job);
    }

    @GetMapping("/{job}")
    @Transactional(readOnly=true, isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Report report(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID job) {
        Job header = jobs(scope,job).stream().findFirst().orElseThrow(Examples::missing);
        if (header.strategies().contains("auto")) return new Report(header,List.of(),List.of(),List.of());
        var results = db.query("""
                SELECT e.*, left(r.answer,800) AS answer,r.input_tokens,r.output_tokens,
                       (SELECT count(*) FROM groundedrun.experience_use u WHERE u.run_id=e.run_id) AS hits
                FROM groundedrun.visible_result e
                LEFT JOIN groundedrun.chat_run r ON r.id=e.run_id
                WHERE e.job_id=? AND e.library_id=? AND e.username=? AND e.score IS NOT NULL ORDER BY e.position
                """, (r,i) -> new Result(r.getInt("position"), r.getObject("case_id",UUID.class),r.getString("strategy"),
                json.readValue(r.getString("payload"), Example.class), r.getObject("run_id",UUID.class),
                r.getString("answer"), json.readValue(r.getString("score"),Scoring.Score.class),
                r.getBoolean("assisted"), r.getInt("hits"), r.getObject("input_tokens",Integer.class),
                r.getObject("output_tokens",Integer.class)),
                job, scope.library(), scope.username());
        if (header.experienceThreshold() != null) {
            var comparisons = header.strategies().stream()
                    .map(strategy -> ExperienceComparison.of(header, strategy, results)).toList();
            return new Report(header, List.of(), results, comparisons);
        }
        var summaries = header.strategies().stream().map(strategy -> Scoring.summarize(strategy,
                results.stream().filter(r -> r.strategy().equals(strategy)).map(Result::score).toList())).toList();
        return new Report(header,summaries,results,List.of());
    }

    @PostMapping("/{job}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void cancel(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID job) {
        work.beforeCommit(scope, LibraryAccess.Role.READER);
        if (db.update("""
                UPDATE groundedrun.evaluation_job j SET status='cancelled',finished_at=now()
                FROM groundedrun.evaluation_dataset d WHERE j.dataset_id=d.id AND d.library_id=? AND d.username=?
                  AND j.id=? AND j.status IN ('queued','running')
                """, scope.library(),scope.username(),job)==0) {
            if (jobs(scope,job).isEmpty()) throw missing();
            throw conflict("任务已经结束");
        }
    }
}
