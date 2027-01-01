package io.github.liqihua.groundedrun.agent;

import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Actions are ordered. A null argument is chosen by ReactAgent. */
record TaskPlan(String mode, List<Action> actions) {
    record Action(AgentTool tool, String argument, AgentTool dependsOn, HistoryGuard condition) {
        Action(AgentTool tool, String argument, AgentTool dependsOn) {
            this(tool, argument, dependsOn, null);
        }

        Action(AgentTool tool, String argument) {
            this(tool, argument, null);
        }
    }

    TaskPlan {
        actions = List.copyOf(actions);
    }

    static TaskPlan autonomous() {
        return new TaskPlan("agent", List.of());
    }

    static TaskPlan single(String mode, AgentTool tool, String argument) {
        return new TaskPlan(mode, List.of(new Action(tool, argument)));
    }

    List<AgentTool> tools() {
        return actions.stream().map(Action::tool).toList();
    }

    Action action(AgentTool tool) {
        return action(tool, 0);
    }

    Action action(AgentTool tool, long occurrence) {
        return actions.stream().filter(a -> a.tool() == tool).skip(occurrence).findFirst().orElse(null);
    }

    boolean support() {
        return ("guide".equals(mode) || "symptom".equals(mode)) && actions.size() == 1
                && actions.getFirst().tool() == AgentTool.SEARCH && !conditional();
    }

    boolean conditional() {
        return actions.stream().anyMatch(a -> a.condition != null);
    }

    // This is the only shape the scope classifier can approve. The user supplies both names,
    // the server supplies the action order, target IDs, dependencies and condition polarity.
    HistoryCondition perFileCondition() {
        if (!tools().equals(List.of(AgentTool.STATUS, AgentTool.STATUS, AgentTool.VERSIONS, AgentTool.VERSIONS)))
            return null;
        HistoryCondition predicate = null;
        for (int i = 0; i < 2; i++) {
            var status = actions.get(i);
            var history = actions.get(i + 2);
            if (!TaskPlanner.fullFilename(status.argument) || status.dependsOn != null || status.condition != null
                    || !status.argument.equals(history.argument) || history.dependsOn != AgentTool.STATUS
                    || history.condition == null) return null;
            if (predicate == null) predicate = history.condition.terms().getFirst().condition();
            if (!history.condition.equals(HistoryGuard.single(i + 1, predicate))) return null;
        }
        return actions.getFirst().argument.equalsIgnoreCase(actions.get(1).argument) ? null : predicate;
    }

    boolean comparison() {
        return action(AgentTool.STATUS, 1) != null;
    }

    boolean multipleTargets() {
        return conditional() ? actions.stream().map(Action::argument).distinct().count() > 1 : comparison();
    }

    /** One-based IDs are stable within this plan, including repeated tools on distinct targets. */
    record PlanStep(int id, Action action, List<Integer> requires, Integer targetIndex) {
        Integer prerequisite() {
            return requires.isEmpty() ? null : requires.getFirst();
        }

        // No user text, extracted entities or result identifiers in intermediate events.
        Map<String, Object> progress() {
            var data = new LinkedHashMap<String, Object>();
            data.put("stepId", id);
            data.put("tool", action.tool.id);
            data.put("dependsOn", action.dependsOn == null ? List.of() : List.of(action.dependsOn.id));
            data.put("requires", requires);
            var guard = action.condition;
            if (guard != null) {
                if (guard.terms().size() == 1) {
                    data.put("condition", guard.terms().getFirst().condition().name());
                } else {
                    data.put("condition", guard.operator().name());
                    data.put("criteria", guard.terms());
                }
            }
            if (targetIndex != null) data.put("targetIndex", targetIndex);
            return data;
        }
    }

    List<PlanStep> steps() {
        var result = new ArrayList<PlanStep>();
        boolean pair = multipleTargets();
        var statuses = new ArrayList<Integer>();
        for (var action : actions) {
            List<Integer> requires = List.of();
            if (action.condition != null) {
                requires = action.condition.targets().stream().map(n -> statuses.get(n - 1)).sorted().toList();
            } else if (action.dependsOn != null) {
                requires = List.of(result.stream().filter(s -> s.action.tool == action.dependsOn
                                && java.util.Objects.equals(s.action.argument, action.argument))
                        .map(PlanStep::id).findFirst().orElseThrow(() -> new IllegalArgumentException("未找到前置步骤")));
            }
            Integer target = null;
            if (pair) target = actions.getFirst().argument.equals(action.argument) ? 1 : 2;
            int id = result.size() + 1;
            result.add(new PlanStep(id, action, requires, target));
            if (action.tool == AgentTool.STATUS) statuses.add(id);
        }
        return List.copyOf(result);
    }

    Map<String, Object> progress(int count, String executionMode, List<PlanStep> steps) {
        return Map.of("mode", mode, "executionMode", executionMode, "toolCount", count,
                "steps", steps.stream().map(PlanStep::progress).toList());
    }

    String request(String task, ObjectMapper json) {
        if (actions.isEmpty()) return task;
        record Call(String name, Map<String, String> arguments) {}
        var calls = actions.stream().map(a -> new Call(a.tool.id,
                a.argument == null ? Map.of() : a.tool.arguments(a.argument))).toList();
        return task + "\n按顺序执行计划，补全缺少的参数：\n" + json.writeValueAsString(calls);
    }
}
