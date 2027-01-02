package io.github.liqihua.groundedrun.evaluation;

import io.github.liqihua.groundedrun.models.WorkspaceModels;
import io.github.liqihua.groundedrun.access.WorkAccess;
import io.github.liqihua.groundedrun.access.LibraryAccess;
import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.chat.EvaluationChat;
import io.github.liqihua.groundedrun.agent.AgentBenchmark;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
class EvaluationWorker {
    private record Task(UUID id, LibraryScope scope, Examples.Corpus corpus, String model, UUID revision, int total,
                        Double experienceThreshold, boolean agent) {}
    private record Entry(int position, String strategy, boolean assisted, Examples.Example example) {}
    private static final Logger log = LoggerFactory.getLogger(EvaluationWorker.class);
    private final AtomicBoolean busy = new AtomicBoolean();
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Examples examples;
    private final EvaluationExperiences experiences;
    private final EvaluationChat chat;
    private final AgentBenchmark benchmark;
    private final LibraryAccess access;
    private final WorkspaceModels models;
    private final WorkAccess work;
    private final TransactionTemplate tx;

    EvaluationWorker(WorkAccess work, TransactionTemplate tx, JdbcTemplate db, ObjectMapper json,
                     Examples examples, EvaluationChat chat, LibraryAccess access,
                     EvaluationExperiences experiences, WorkspaceModels models, AgentBenchmark benchmark) {
        this.benchmark = benchmark;
        this.work = work;
        this.tx = tx;
        this.db = db;
        this.json = json;
        this.examples = examples;
        this.experiences = experiences;
        this.chat = chat;
        this.access = access;
        this.models = models;
    }

    // Claim atomically. Never hold a SQL transaction or block the indexing scheduler during inference.
    @Scheduled(fixedDelay = 1000)
    public void poll() {
        if (!busy.compareAndSet(false,true)) return;
        try {
            db.update("""
                    UPDATE groundedrun.evaluation_job SET status='failed',finished_at=now(),message='执行中断，请重新发起评测'
                    WHERE status='running' AND heartbeat<now()-interval '10 minutes'
                    """);
            var task = tx.execute(status -> claim());
            if (task == null) busy.set(false);
            else Thread.startVirtualThread(() -> execute(task));
        } catch (RuntimeException e) {
            busy.set(false);
            throw e;
        }
    }

    private Task claim() {
        var rows = db.query("""
                SELECT j.id,d.library_id,d.username,j.work_scope,j.backend,j.corpus,j.model,j.model_revision,j.total,j.experience_threshold,j.strategies
                FROM groundedrun.evaluation_job j JOIN groundedrun.evaluation_dataset d ON d.id=j.dataset_id
                WHERE j.status='queued' ORDER BY j.created_at LIMIT 1 FOR UPDATE OF j SKIP LOCKED
                """, (r,i) -> new Task(r.getObject("id",UUID.class),
                owner(r.getString("work_scope"), r.getObject("library_id", UUID.class), r.getString("username")),
                new Examples.Corpus(r.getString("backend"),r.getString("corpus")),r.getString("model"),r.getObject("model_revision",UUID.class),r.getInt("total"),
                r.getObject("experience_threshold",Double.class), "auto,economy".equals(r.getString("strategies"))));
        if (rows.isEmpty()) return null;
        var task = rows.getFirst();
        try {
            work.fence(task.scope(), LibraryAccess.Role.READER);
        } catch (WorkAccess.Revoked denied) {
            db.update("""
                    UPDATE groundedrun.evaluation_job SET status='failed',finished_at=now(),message='执行权限已变化，请重新评测'
                    WHERE id=?
                    """, task.id());
            return null;
        }
        db.update("UPDATE groundedrun.evaluation_job SET status='running',heartbeat=now() WHERE id=?", task.id());
        return task;
    }

    private LibraryScope owner(String ticket, UUID library, String user) {
        var scope = work.decode(ticket, library);
        if (!user.equals(scope.username())) throw new WorkAccess.Revoked();
        return scope;
    }

    private boolean current(Task task, WorkspaceModels.Policy policy) {
        access.require(task.scope(), LibraryAccess.Role.READER);
        if (!task.model().equals(policy.model()) || !policy.revision().equals(task.revision()) || !task.corpus().equals(examples.corpus(task.scope()))) {
            finish(task,"failed","知识库版本、向量后端或模型已变化，请重新评测");
            return false;
        }
        if (!experiences.current(task.id(), task.scope(), task.corpus().backend(), task.experienceThreshold())) {
            finish(task,"failed","评测经验、可见性、索引或召回阈值已变化，请重新评测");
            return false;
        }
        return true;
    }

    private void execute(Task task) {
        try {
            int failures = 0;
            for (int n=1; n<=task.total(); n++) {
                var policy = models.policy(task.scope().workspace());
                if (db.update("""
                        UPDATE groundedrun.evaluation_job SET heartbeat=now() WHERE id=? AND status='running'
                        """,task.id()) == 0 || !current(task, policy)) return;
                if (task.agent()) {
                    if (!evaluateAgent(task, n, policy)) return;
                    continue;
                }
                var row = db.query("""
                        SELECT position,strategy,assisted,payload FROM groundedrun.visible_result
                        WHERE job_id=? AND position=? AND library_id=? AND username=?
                        """, (r,i) -> new Entry(r.getInt(1),r.getString(2),r.getBoolean(3),json.readValue(r.getString(4),Examples.Example.class)),
                        task.id(),n,task.scope().library(),task.scope().username()).stream().findFirst();
                if (row.isEmpty()) {
                    finish(task,"failed","样例来源已不可访问");
                    return;
                }
                var entry = row.get();
                var sample = entry.example();
                var run = chat.run(task.scope(), sample.question(), sample.context(),
                        entry.strategy().contains("rerank"), entry.strategy().contains("rewrite"),
                        entry.assisted() ? task.id() : null, policy);
                if (!current(task, models.policy(task.scope().workspace()))) return;
                var score = Scoring.score(sample, run);
                if (score.status().equals("failed")) failures++;
                var proof = EvidenceScore.of(sample,run);
                if (!work.publish(task.scope(), LibraryAccess.Role.READER, () -> {
                    if (!running(task)) return false;
                    db.update("""
                            UPDATE groundedrun.evaluation_result SET run_id=?,score=?::jsonb
                            WHERE job_id=? AND position=?
                            """,run.runId(),json.writeValueAsString(score),task.id(),entry.position());
                    db.update("INSERT INTO groundedrun.evaluation_proof VALUES(?,?,?::jsonb)",
                            task.id(),entry.position(),json.writeValueAsString(proof));
                    return true;
                })) return;
            }
            int count = failures;
            work.publish(task.scope(), LibraryAccess.Role.READER, () -> {
                finish(task, count==task.total() ? "failed" : "completed",
                        count==0 ? null : count + " 次问答失败，请查看追踪");
                return null;
            });
        } catch (RuntimeException e) {
            log.warn("Evaluation {} stopped ({})", task.id(), e.getClass().getSimpleName());
            finish(task,"failed","无法继续执行，请检查访问权限、模型和索引状态");
        } finally {
            busy.set(false);
        }
    }

    // Serialize result publication with cancellation, without holding a connection across inference.
    private boolean running(Task task) {
        return !db.queryForList("""
                SELECT id FROM groundedrun.evaluation_job WHERE id=? AND status='running' FOR UPDATE
                """, UUID.class,task.id()).isEmpty();
    }

    private boolean evaluateAgent(Task task, int position, WorkspaceModels.Policy policy) {
        record Trial(String strategy, AgentBenchmark.Sample sample) {}
        var trial = db.queryForObject("""
                SELECT strategy,payload FROM groundedrun.evaluation_agent_case WHERE job_id=? AND position=?
                """, (r,i) -> new Trial(r.getString(1),json.readValue(r.getString(2),AgentBenchmark.Sample.class)),
                task.id(),position);
        var grade = benchmark.evaluate(task.scope(),trial.sample(),trial.strategy().equals("economy"),policy);
        if (!current(task,models.policy(task.scope().workspace()))) return false;
        return work.publish(task.scope(),LibraryAccess.Role.READER, () -> running(task) && db.update("""
                UPDATE groundedrun.evaluation_agent_case SET run_id=?,grade=?::jsonb WHERE job_id=? AND position=?
                """,grade.runId(),json.writeValueAsString(grade),task.id(),position)==1);
    }

    private void finish(Task task, String status, String message) {
        db.update("""
                UPDATE groundedrun.evaluation_job SET status=?,message=?,finished_at=now()
                WHERE id=? AND status='running'
                """,status,message,task.id());
    }
}
