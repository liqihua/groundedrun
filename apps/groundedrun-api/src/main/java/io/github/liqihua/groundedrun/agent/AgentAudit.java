package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.access.LibraryScope;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Repository
class AgentAudit {
    record Step(int sequence, String tool, String status, long durationMs, int resultCount, boolean corrective, OffsetDateTime createdAt) {}
    record Run(UUID runId, String mode, String executionMode, String status, OffsetDateTime startedAt, OffsetDateTime finishedAt,
               Long durationMs, String model, Integer modelCalls, Integer requestedCalls, Integer meteredCalls,
               Long inputTokens, Long outputTokens, int planningCalls, Long planningInputTokens,
               Long planningOutputTokens, Long planningMs, String budgetReason) {}
    record Recent(UUID runId, String status, OffsetDateTime startedAt, OffsetDateTime finishedAt,
                  int stepCount, String firstTool) {}
    record Detail(Run run, List<Step> steps) {}

    private final JdbcTemplate db;

    private final String model;

    AgentAudit(JdbcTemplate db, @Value("${spring.ai.ollama.chat.model}") String model) {
        this.db = db;
        this.model = model;
    }

    Set<String> disabled(LibraryScope scope) {
        return Set.copyOf(db.queryForList("""
                SELECT tool FROM (
                  SELECT DISTINCT ON (tool) tool, enabled FROM groundedrun.agent_tool_change
                  WHERE library_id=? ORDER BY tool,revision DESC
                ) latest WHERE NOT enabled
                """, String.class, scope.library()));
    }

    void configure(LibraryScope scope, AgentTool tool, boolean enabled) {
        db.update("INSERT INTO groundedrun.agent_tool_change(library_id,tool,enabled,changed_by) VALUES (?,?,?,?)",
                scope.library(), tool.id, enabled, scope.username());
    }

    UUID begin(LibraryScope scope, String mode) {
        var id = UUID.randomUUID();
        boolean agent = "agent".equals(mode);
        Integer initial = agent ? 0 : null;
        db.update("""
                INSERT INTO groundedrun.agent_run(id,library_id,username,mode,model,model_calls,requested_calls,metered_calls)
                VALUES (?,?,?,?,?,?,?,?)
                """, id, scope.library(), scope.username(), mode, agent ? model : null, initial, initial, initial);
        return id;
    }

    void route(UUID id, String executionMode) {
        // Direct execution has a known zero cost. Missing model usage must stay unknown.
        if (db.update("""
                UPDATE groundedrun.agent_run SET execution_mode=?,
                    input_tokens=CASE WHEN ? THEN 0 ELSE input_tokens END,
                    output_tokens=CASE WHEN ? THEN 0 ELSE output_tokens END
                WHERE id=? AND mode='agent' AND status='running' AND execution_mode IS NULL
                """, executionMode, "direct".equals(executionMode), "direct".equals(executionMode), id) != 1)
            throw new java.util.concurrent.CancellationException();
    }

    void planned(UUID id, Integer input, Integer output, long ms) {
        boolean measured = input != null && input > 0 && output != null && output > 0;
        if (db.update("""
                UPDATE groundedrun.agent_run SET model_calls=model_calls+1, metered_calls=metered_calls+?,
                    input_tokens=?,output_tokens=?,planning_calls=1,planning_input_tokens=?,
                    planning_output_tokens=?,planning_ms=?
                WHERE id=? AND status='running' AND execution_mode='planned' AND model_calls=0
                """, measured ? 1 : 0, measured ? input : null, measured ? output : null,
                measured ? input : null, measured ? output : null, ms, id) != 1)
            throw new java.util.concurrent.CancellationException();
    }

    // ModelCompleted includes the rounds that propose tools and the final response.
    // Persist only counters. Missing provider usage must never turn into a zero-cost call.
    void modelCompleted(UUID id, int requested, Integer input, Integer output) {
        boolean measured = input != null && input > 0 && output != null && output > 0;
        db.update("""
                UPDATE groundedrun.agent_run SET model_calls=model_calls+1, requested_calls=requested_calls+?,
                    metered_calls=metered_calls+?, input_tokens=coalesce(input_tokens,0)+?,
                    output_tokens=coalesce(output_tokens,0)+?
                WHERE id=? AND status='running' AND mode='agent'
                """, requested, measured ? 1 : 0, measured ? input : 0, measured ? output : 0, id);
    }

    boolean record(UUID id, int sequence, String tool, String status, long durationMs, int count, boolean corrective) {
        // Serialize with cancellation. A late tool result cannot extend a stopped run.
        return db.update("""
                INSERT INTO groundedrun.agent_tool_call(run_id,sequence,tool,status,duration_ms,result_count,corrective)
                SELECT id,?,?,?,?,?,? FROM groundedrun.agent_run WHERE id=? AND status='running' FOR UPDATE
                """, sequence, tool, status, durationMs, count, corrective, id) == 1;
    }

    boolean finish(UUID id, String status) {
        return finish(id, status, null);
    }

    boolean finish(UUID id, String status, String reason) {
        return db.update("""
                UPDATE groundedrun.agent_run SET status=?,finished_at=now(),budget_reason=?
                WHERE id=? AND status='running'
                """, status, reason, id) == 1;
    }

    boolean cancel(LibraryScope scope, UUID id) {
        return db.update("""
                UPDATE groundedrun.agent_run SET status='cancelled',finished_at=now()
                WHERE id=? AND library_id=? AND username=? AND mode='agent' AND status='running'
                """, id, scope.library(), scope.username()) == 1;
    }

    List<Recent> recent(LibraryScope scope) {
        return db.query("""
                SELECT r.id AS run_id,r.status,r.started_at,r.finished_at,
                       (SELECT count(*) FROM groundedrun.agent_tool_call c WHERE c.run_id=r.id) AS step_count,
                       (SELECT tool FROM groundedrun.agent_tool_call c WHERE c.run_id=r.id AND sequence=1) AS first_tool
                FROM groundedrun.agent_run r
                WHERE r.library_id=? AND r.username=? AND r.mode='agent'
                ORDER BY r.started_at DESC,r.id DESC LIMIT 20
                """, DataClassRowMapper.newInstance(Recent.class), scope.library(), scope.username());
    }

    // A process restart can otherwise leave an interrupted run looking live forever.
    @Scheduled(fixedDelay = 60000)
    void expire() {
        db.update("""
                UPDATE groundedrun.agent_run SET status='failed',finished_at=now()
                WHERE status='running' AND started_at < now() - interval '5 minutes'
                """);
    }

    Detail detail(LibraryScope scope, UUID id) {
        var run = db.query("""
                SELECT id AS run_id,mode,execution_mode,status,started_at,finished_at,
                       round(extract(epoch FROM finished_at-started_at)*1000)::bigint AS duration_ms,
                       model,model_calls,requested_calls,metered_calls,planning_calls,planning_input_tokens,
                       planning_output_tokens,planning_ms,budget_reason,
                       CASE WHEN model_calls=metered_calls THEN input_tokens END AS input_tokens,
                       CASE WHEN model_calls=metered_calls THEN output_tokens END AS output_tokens
                FROM groundedrun.agent_run
                WHERE id=? AND library_id=? AND username=?
                """, DataClassRowMapper.newInstance(Run.class), id, scope.library(), scope.username())
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到运行"));
        var steps = db.query("SELECT * FROM groundedrun.agent_tool_call WHERE run_id=? ORDER BY sequence",
                DataClassRowMapper.newInstance(Step.class), id);
        return new Detail(run, steps);
    }
}
