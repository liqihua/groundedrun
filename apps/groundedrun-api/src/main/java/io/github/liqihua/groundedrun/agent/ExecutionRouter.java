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

    enum Reason {
        CUSTOM_AGENT, BOUND_STEPS, DOCUMENT_GUIDANCE, SYMPTOM_LOOKUP, CHECK_STATUS, CONFIRM_SCOPE, EXTRACT_FIELDS, DYNAMIC_TASK, INCOMPLETE_ARGUMENTS,
        EXECUTOR_DISABLED, UNSAFE_PLAN, SCOPE_REQUIRED, NO_MODEL_BUDGET, MODEL_REQUIRED, USER_CHOICE, TOOLS_UNAVAILABLE
    }

    Reason reason(Route route, TaskPlan plan) {
        if (route == Route.DIRECT && plan.support())
            return "symptom".equals(plan.mode()) ? Reason.SYMPTOM_LOOKUP : Reason.DOCUMENT_GUIDANCE;
        return switch (route) {
            case DIRECT -> plan.conditional() ? Reason.CHECK_STATUS : Reason.BOUND_STEPS;
            case CLARIFY -> Reason.UNSAFE_PLAN;
            case REACT -> !enabled ? Reason.EXECUTOR_DISABLED :
                    plan.actions().isEmpty() || plan.actions().stream().anyMatch(a -> a.argument() == null)
                            ? Reason.INCOMPLETE_ARGUMENTS : Reason.DYNAMIC_TASK;
        };
    }

    private static final Pattern DYNAMIC = Pattern.compile("如果|假如|要是|否则|一旦|仅当|取决于|若|视情况|决定是否|为什么|为啥|分析原因");
    private final boolean enabled;

    ExecutionRouter(@Value("${groundedrun.agent.executor-enabled:true}") boolean enabled) {
        this.enabled = enabled;
    }

    Route route(String task, TaskPlan plan) {
        if ("clarify".equals(plan.mode())) return Route.CLARIFY;
        // A conditional action must never be exposed as an unconditional model callback.
        if (plan.conditional()) return enabled && "rules".equals(plan.mode()) && valid(plan)
                ? Route.DIRECT : Route.CLARIFY;
        if (plan.support() && enabled) return valid(plan) ? Route.DIRECT : Route.CLARIFY;
        if (!enabled || !"rules".equals(plan.mode()) || plan.actions().isEmpty()
                || plan.actions().stream().anyMatch(a -> a.argument() == null)) return Route.REACT;
        if (!valid(plan)) return Route.CLARIFY;
        // For a fixed metadata comparison both diagnoses come directly from the status tools.
        if (DYNAMIC.matcher(task).find() && !plan.comparison()) return Route.REACT;
        return Route.DIRECT;
    }

    boolean canResume(TaskPlan plan) {
        return enabled && "rules".equals(plan.mode()) && !plan.actions().isEmpty()
                && plan.actions().stream().noneMatch(a -> a.argument() == null) && valid(plan);
    }

    boolean mayPlan(String task, TaskPlan plan) {
        if ("scope".equals(plan.mode())) return enabled && plan.perFileCondition() != null && valid(plan);
        return enabled && "agent".equals(plan.mode()) && !DYNAMIC.matcher(task).find();
    }

    // Validate the complete plan before any tool runs. Session also checks the live catalog and permissions.
    boolean valid(TaskPlan plan) {
        if (plan.actions().size() > ToolRuntime.MAX_CALLS) return false;
        var counts = new EnumMap<AgentTool, Integer>(AgentTool.class);
        var seen = new HashSet<List<String>>();
        var lookup = plan.action(DOCUMENTS);
        if (plan.conditional()) {
            if (!validGuardedShape(plan)) return false;
        } else if (plan.comparison() && !plan.tools().equals(List.of(STATUS, VERSIONS, STATUS, VERSIONS))) return false;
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
            if (!plan.conditional() && tool == VERSIONS && plan.action(STATUS) != null
                    && !value.equals(plan.action(STATUS, count - 1).argument())) return false;
        }
        return true;
    }

    private boolean validGuardedShape(TaskPlan plan) {
        if (!"rules".equals(plan.mode()) && !(("scope".equals(plan.mode()) || "planned".equals(plan.mode()))
                && plan.perFileCondition() != null)) return false;
        var actions = plan.actions();
        int offset = plan.action(DOCUMENTS) == null ? 0 : 1;
        int statuses = plan.comparison() ? 2 : 1;
        int histories = actions.size() - offset - statuses;
        if (histories < 1 || histories > statuses || offset == 1 && plan.multipleTargets()) return false;
        var names = new HashSet<String>();
        for (int i = 0; i < actions.size(); i++) {
            var action = actions.get(i);
            String name = action.argument();
            if (name == null || plan.multipleTargets() && !TaskPlanner.fullFilename(name)) return false;
            names.add(name.toLowerCase(Locale.ROOT));
            if (i < offset) {
                if (action.tool() != DOCUMENTS || action.dependsOn() != null || action.condition() != null) return false;
            } else if (i < offset + statuses) {
                if (action.tool() != STATUS || action.condition() != null
                        || action.dependsOn() != (offset == 0 ? null : DOCUMENTS)) return false;
            } else if (action.tool() != VERSIONS || action.dependsOn() != STATUS || action.condition() == null
                    || action.condition().targets().stream().anyMatch(n -> n > statuses)) return false;
        }
        return names.size() == (plan.multipleTargets() ? 2 : 1);
    }
}
