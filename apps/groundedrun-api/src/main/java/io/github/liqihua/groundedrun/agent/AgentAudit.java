package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.access.LibraryScope;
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
    record Step(int sequence, String tool, String status, long durationMs, int resultCount, OffsetDateTime createdAt) {}
    record Run(UUID runId, String mode, String status, OffsetDateTime startedAt, OffsetDateTime finishedAt) {}
    record Recent(UUID runId, String status, OffsetDateTime startedAt, OffsetDateTime finishedAt,
                  int stepCount, String firstTool) {}
    record Detail(Run run, List<Step> steps) {}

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
        db.update("INSERT INTO groundedrun.agent_tool_change(library_id,tool,enabled,changed_by) VALUES (?,?,?,?)",
                scope.library(), tool.id, enabled, scope.username());
    }

    UUID begin(LibraryScope scope, String mode) {
        var id = UUID.randomUUID();
        db.update("INSERT INTO groundedrun.agent_run(id,library_id,username,mode) VALUES (?,?,?,?)",
                id, scope.library(), scope.username(), mode);
        return id;
    }

    boolean record(UUID id, int sequence, String tool, String status, long durationMs, int count) {
        // Serialize with cancellation. A late tool result cannot extend a stopped run.
        return db.update("""
                INSERT INTO groundedrun.agent_tool_call(run_id,sequence,tool,status,duration_ms,result_count)
                SELECT id,?,?,?,?,? FROM groundedrun.agent_run WHERE id=? AND status='running' FOR UPDATE
                """, sequence, tool, status, durationMs, count, id) == 1;
    }

    boolean finish(UUID id, String status) {
        return db.update("""
                UPDATE groundedrun.agent_run SET status=?,finished_at=now()
                WHERE id=? AND status='running'
                """, status, id) == 1;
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
                SELECT id AS run_id,mode,status,started_at,finished_at FROM groundedrun.agent_run
                WHERE id=? AND library_id=? AND username=?
                """, DataClassRowMapper.newInstance(Run.class), id, scope.library(), scope.username())
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到运行"));
        var steps = db.query("SELECT * FROM groundedrun.agent_tool_call WHERE run_id=? ORDER BY sequence",
                DataClassRowMapper.newInstance(Step.class), id);
        return new Detail(run, steps);
    }
}
