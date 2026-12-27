package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.access.LibraryScope;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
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

    void record(UUID id, int sequence, String tool, String status, long durationMs, int count) {
        db.update("""
                INSERT INTO groundedrun.agent_tool_call(run_id,sequence,tool,status,duration_ms,result_count)
                VALUES (?,?,?,?,?,?)
                """, id, sequence, tool, status, durationMs, count);
    }

    void finish(UUID id, String status) {
        db.update("UPDATE groundedrun.agent_run SET status=?,finished_at=now() WHERE id=?", status, id);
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
