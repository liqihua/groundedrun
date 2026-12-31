package io.github.liqihua.groundedrun.agent;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import static io.github.liqihua.groundedrun.agent.AgentTool.*;

/** Decide once, before dispatch. Never fall back to a second executor after partial execution. */
@Component
class ExecutionRouter {
    enum Route { DIRECT, REACT, CLARIFY }

    private static final Pattern DYNAMIC = Pattern.compile("如果|假如|要是|否则|一旦|仅当|取决于|若|视情况|决定是否|为什么|为啥|分析原因");
    private final boolean enabled;

    ExecutionRouter(@Value("${groundedrun.agent.executor-enabled:true}") boolean enabled) {
        this.enabled = enabled;
    }

    Route route(String task, TaskPlan plan) {
        if ("clarify".equals(plan.mode())) return Route.CLARIFY;
        // A conditional action must never be exposed as an unconditional model callback.
        if (plan.conditional()) return enabled && valid(plan) ? Route.DIRECT : Route.CLARIFY;
        if (!enabled || !"rules".equals(plan.mode()) || plan.actions().isEmpty()
                || plan.actions().stream().anyMatch(a -> a.argument() == null)) return Route.REACT;
        if (!valid(plan)) return Route.CLARIFY;
        if (DYNAMIC.matcher(task).find()) return Route.REACT;
        return Route.DIRECT;
    }

    boolean mayPlan(String task, TaskPlan plan) {
        return enabled && "agent".equals(plan.mode()) && !DYNAMIC.matcher(task).find();
    }

    // Validate the complete plan before any tool runs. Session also checks the live catalog and permissions.
    boolean valid(TaskPlan plan) {
        if (plan.actions().size() > ToolRuntime.MAX_CALLS) return false;
        var counts = new EnumMap<AgentTool, Integer>(AgentTool.class);
        var seen = new HashSet<List<String>>();
        var lookup = plan.action(DOCUMENTS);
        if (plan.conditional() && (!"rules".equals(plan.mode())
                || !(plan.tools().equals(List.of(STATUS, VERSIONS))
                     || plan.tools().equals(List.of(DOCUMENTS, STATUS, VERSIONS)))
                || plan.action(STATUS).dependsOn() != (lookup == null ? null : DOCUMENTS))) return false;
        if (plan.comparison() && !plan.tools().equals(List.of(STATUS, VERSIONS, STATUS, VERSIONS))) return false;
        for (var action : plan.actions()) {
            var tool = action.tool();
            String value = tool.validateValue(action.argument());
            if (value == null || !value.equals(action.argument()) || !seen.add(List.of(tool.id, value.toLowerCase(Locale.ROOT))))
                return false;
            int count = counts.merge(tool, 1, Integer::sum);
            if (count > ToolRuntime.PER_TOOL || count > 1 && !plan.comparison()) return false;
            if (action.condition() != null) {
                if (tool != VERSIONS || action.dependsOn() != STATUS || !counts.containsKey(STATUS)) return false;
            } else if (action.dependsOn() != null && (action.dependsOn() != DOCUMENTS || tool != STATUS && tool != VERSIONS
                    || !counts.containsKey(DOCUMENTS) || !value.equals(lookup.argument()))) return false;
            if (tool == VERSIONS && plan.action(STATUS) != null
                    && !value.equals(plan.action(STATUS, count - 1).argument())) return false;
        }
        return true;
    }
}
