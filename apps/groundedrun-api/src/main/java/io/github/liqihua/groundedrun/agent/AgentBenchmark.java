package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.models.WorkspaceModels;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import java.util.stream.Collectors;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

/** Evaluate the production, permission-checked diagnostic path. Never pass expectations to the agent. */
@Service
public class AgentBenchmark {
    public record Goal(String tool, String contains) {}
    public record Sample(String task, List<Goal> steps) {}
    public record Observed(String tool, String status, boolean matched, int count, long durationMs) {}
    public record Grade(UUID runId, String status, boolean passed, List<Observed> steps) {}

    private final DiagnosticAgent agent;
    private final ToolRuntime runtime;

    AgentBenchmark(DiagnosticAgent agent, ToolRuntime runtime) {
        this.agent = agent;
        this.runtime = runtime;
    }

    public List<Sample> validate(LibraryScope scope, List<Sample> tasks) {
        if (tasks.isEmpty() || tasks.size() > 100) throw invalid("请提供 1 至 100 道 Agent 任务");
        var tools = runtime.catalog(scope).stream().filter(ToolRuntime.Descriptor::enabled)
                .map(ToolRuntime.Descriptor::name).collect(Collectors.toSet());
        var seen = new HashSet<String>();
        var validated = new ArrayList<Sample>();
        for (var task : tasks) {
            if (task == null || task.task == null || task.task.isBlank() || task.task.length() > 1024 ||
                    task.task.indexOf(0) >= 0 || !seen.add(task.task.strip())) throw invalid("任务不能为空、重复或超过 1024 个字符");
            if (task.steps == null || task.steps.size() < 2 || task.steps.size() > ToolRuntime.MAX_CALLS)
                throw invalid("每道任务需指定 2 至 6 个有序步骤");
            Map<String,Integer> counts = new HashMap<>();
            var goals = new ArrayList<Goal>();
            for (var goal : task.steps) {
                if (goal == null || goal.tool == null || !tools.contains(goal.tool)
                        || counts.merge(goal.tool,1,Integer::sum) > ToolRuntime.PER_TOOL)
                    throw invalid("请使用当前可执行的内置工具，每种工具最多两次");
                String term = Objects.toString(goal.contains,"").strip();
                if (term.length()>200 || term.indexOf(0)>=0) throw invalid("结果关键词最多 200 个字符");
                goals.add(new Goal(goal.tool,term));
            }
            validated.add(new Sample(task.task.strip(),goals));
        }
        return validated;
    }

    private static ResponseStatusException invalid(String reason) {
        return new ResponseStatusException(BAD_REQUEST, reason);
    }

    public Grade evaluate(LibraryScope scope, Sample sample, boolean economy, WorkspaceModels.Policy policy) {
        var report = agent.evaluate(scope, sample.task, economy ? 0 : null, policy);
        var actual = new ArrayList<Observed>();
        for (var step : report.steps()) {
            var goal = actual.size() < sample.steps.size() ? sample.steps.get(actual.size()) : null;
            boolean match = goal != null && goal.tool.equals(step.tool()) && "ok".equals(step.status())
                    && (goal.contains.isEmpty() || step.summary().contains(goal.contains));
            actual.add(new Observed(step.tool(),step.status(),match,step.items().size(),step.durationMs()));
        }
        boolean passed = "completed".equals(report.status()) && actual.size() == sample.steps.size()
                && actual.stream().allMatch(Observed::matched);
        return new Grade(report.runId(),report.status(),passed,actual);
    }
}
