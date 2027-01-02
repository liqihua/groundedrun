package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.access.ManagementAudit;
import io.github.liqihua.groundedrun.mcp.McpTools;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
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
               Long planningOutputTokens, Long planningMs, String budgetReason,
               String routeReason, String clarificationReason, Integer maxModelCalls, Integer startedCalls,
               Integer maxInputTokens, Integer maxTotalTokens, Integer timeoutMs,
               UUID parentRunId, String resumeChoice, UUID resumedBy,
               UUID appId, Integer appVersion, Boolean appDebug, UUID appPublication) {}
    record Recent(UUID runId, String status, OffsetDateTime startedAt, OffsetDateTime finishedAt,
                  int stepCount, String firstTool, boolean resumed, UUID appId, Integer appVersion, Boolean appDebug) {}
    record Skip(int stepId, String tool, Integer targetIndex, String reason, String conditionLabel) {}
    record Detail(Run run, List<Step> steps, List<Skip> skipped, List<AgentSkills.Use> skills) {}

    private final JdbcTemplate db;


    AgentAudit(JdbcTemplate db) {
        this.db = db;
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
        ManagementAudit.bindToolChange(db, scope.library());
        db.update("INSERT INTO groundedrun.agent_tool_change(library_id,tool,enabled,changed_by) VALUES (?,?,?,?)",
                scope.library(), tool.id, enabled, scope.username());
    }

    UUID begin(LibraryScope scope, String mode, PendingChoices.Selection selection, String model, AgentApps.Launch app, boolean evaluation) {
        var id = UUID.randomUUID();
        boolean agent = "agent".equals(mode);
        Integer initial = agent ? 0 : null;
        db.update("""
                INSERT INTO groundedrun.agent_run(id,library_id,username,mode,model,model_calls,requested_calls,metered_calls,
                    parent_run_id,resume_choice,app_id,app_version,app_debug,app_publication,evaluation)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, id, scope.library(), scope.username(), mode, agent ? model : null, initial, initial, initial,
                selection == null ? null : selection.parent(), selection == null ? null : selection.kind().name(),
                app == null ? null : app.id(), app == null ? null : app.version(), app == null ? null : app.debug(),
                app == null || app.debug() ? null : app.token(), evaluation);
        return id;
    }

    void route(UUID id, String executionMode, ExecutionRouter.Reason reason, int allowed, AgentLimits limits) {
        // Direct execution has a known zero cost. Missing model usage must stay unknown.
        if (db.update("""
                UPDATE groundedrun.agent_run SET routed_at=clock_timestamp(),execution_mode=?,route_reason=?,max_model_calls=?,started_calls=0,
                    max_input_tokens=?,max_total_tokens=?,timeout_ms=?,
                    input_tokens=CASE WHEN ? THEN 0 ELSE input_tokens END,
                    output_tokens=CASE WHEN ? THEN 0 ELSE output_tokens END
                WHERE id=? AND mode='agent' AND status='running' AND execution_mode IS NULL
                """, executionMode, reason.name(), allowed, limits.input(), limits.total(), limits.timeoutMs(),
                "direct".equals(executionMode), "direct".equals(executionMode), id) != 1)
            throw new java.util.concurrent.CancellationException();
    }

    @Transactional
    void beforeModel(UUID id, List<AgentSkills.Use> skills, OffsetDateTime skillStarted, Double skillMs) {
        if (db.update("""
                UPDATE groundedrun.agent_run SET started_calls=started_calls+1,
                    skill_started_at=coalesce(skill_started_at,?),skill_ms=coalesce(skill_ms,?)
                WHERE id=? AND status='running' AND started_calls < max_model_calls
                """, skillStarted, skillMs, id) != 1) throw new java.util.concurrent.CancellationException();
        int position = 0;
        for (var skill : skills) {
            db.update("""
                    INSERT INTO groundedrun.agent_skill_use(run_id,version_id,reason,position)
                    VALUES (?,?,?,?) ON CONFLICT (run_id,version_id) DO NOTHING
                    """, id, skill.id(), skill.reason(), ++position);
        }
    }

    void skipped(UUID id, TaskPlan.PlanStep step, PlanExecutor.Skip reason) {
        // HistoryGuard labels contain only ordinals and enum values, never task text or observed data.
        var guard = step.action().condition();
        if (db.update("""
                INSERT INTO groundedrun.agent_step_skip(run_id,step_id,tool,target_index,reason,condition_label)
                SELECT id,?,?,?,?,? FROM groundedrun.agent_run WHERE id=? AND status='running' FOR UPDATE
                """, step.id(), step.action().tool().id, step.targetIndex(), reason.name(),
                guard == null ? null : guard.label(step.targetIndex() != null), id) != 1)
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

    boolean record(UUID id, int sequence, String tool, String status, long durationMs, int count, boolean corrective, McpTools.Bound remote) {
        // Serialize with cancellation. A late tool result cannot extend a stopped run.
        return db.update("""
                INSERT INTO groundedrun.agent_tool_call(run_id,sequence,tool,status,duration_ms,result_count,corrective,mcp_provider,mcp_tool)
                SELECT id,?,?,?,?,?,?,?,? FROM groundedrun.agent_run WHERE id=? AND status='running' FOR UPDATE
                """, sequence, tool, status, durationMs, count, corrective,
                remote == null ? null : remote.provider(), remote == null ? null : remote.name(), id) == 1;
    }

    boolean finish(UUID id, String status) {
        return finish(id, status, null, null);
    }

    boolean finish(UUID id, String status, String reason, String clarification) {
        return db.update("""
                UPDATE groundedrun.agent_run SET status=?,finished_at=now(),budget_reason=?,clarification_reason=?
                WHERE id=? AND status='running'
                """, status, reason, clarification, id) == 1;
    }

    boolean cancel(LibraryScope scope, UUID id) {
        return db.update("""
                UPDATE groundedrun.agent_run SET status='cancelled',finished_at=now()
                WHERE id=? AND library_id=? AND username=? AND mode='agent' AND status='running'
                """, id, scope.library(), scope.username()) == 1;
    }

    List<Recent> recent(LibraryScope scope) {
        return db.query("""
                SELECT r.id AS run_id,r.status,r.started_at,r.finished_at,r.app_id,r.app_version,r.app_debug,
                       EXISTS(SELECT 1 FROM groundedrun.agent_run child WHERE child.parent_run_id=r.id) AS resumed,
                       (SELECT count(*) FROM groundedrun.agent_tool_call c WHERE c.run_id=r.id) AS step_count,
                       (SELECT tool FROM groundedrun.agent_tool_call c WHERE c.run_id=r.id AND sequence=1) AS first_tool
                FROM groundedrun.agent_run r
                WHERE r.library_id=? AND r.username=? AND r.mode='agent' AND NOT r.evaluation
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
                SELECT id AS run_id,mode,execution_mode,status,started_at,finished_at,app_id,app_version,app_debug,app_publication,
                       round(extract(epoch FROM finished_at-started_at)*1000)::bigint AS duration_ms,
                       model,model_calls,requested_calls,metered_calls,planning_calls,planning_input_tokens,
                       planning_output_tokens,planning_ms,budget_reason,route_reason,clarification_reason,
                       max_model_calls,started_calls,max_input_tokens,max_total_tokens,timeout_ms,parent_run_id,resume_choice,
                       (SELECT child.id FROM groundedrun.agent_run child WHERE child.parent_run_id=r.id
                          AND child.library_id=r.library_id AND child.username=r.username) AS resumed_by,
                       CASE WHEN model_calls=metered_calls THEN input_tokens END AS input_tokens,
                       CASE WHEN model_calls=metered_calls THEN output_tokens END AS output_tokens
                FROM groundedrun.agent_run r
                WHERE id=? AND library_id=? AND username=?
                """, DataClassRowMapper.newInstance(Run.class), id, scope.library(), scope.username())
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到运行"));
        var steps = db.query("SELECT * FROM groundedrun.agent_tool_call WHERE run_id=? ORDER BY sequence",
                DataClassRowMapper.newInstance(Step.class), id);
        var skipped = db.query("SELECT * FROM groundedrun.agent_step_skip WHERE run_id=? ORDER BY step_id",
                DataClassRowMapper.newInstance(Skip.class), id);
        var skills = db.query("""
                SELECT v.id,s.name,v.version,u.reason FROM groundedrun.agent_skill_use u
                JOIN groundedrun.skill_version v ON v.id=u.version_id
                JOIN groundedrun.skill s ON s.id=v.skill_id
                WHERE u.run_id=? AND s.library_id=? ORDER BY u.position
                """, (r,i) -> new AgentSkills.Use(r.getObject(1,UUID.class), r.getString(2), r.getInt(3), r.getString(4)),
                id, scope.library());
        return new Detail(run, steps, skipped, skills);
    }
}
