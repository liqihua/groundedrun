package io.github.liqihua.groundedrun.agent;

import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Actions are ordered. A null argument is chosen by ReactAgent. */
record TaskPlan(String mode, List<Action> actions) {
    record Action(AgentTool tool, String argument, AgentTool dependsOn, HistoryCondition condition) {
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

    boolean conditional() {
        return actions.stream().anyMatch(a -> a.condition != null);
    }

    boolean comparison() {
        return action(AgentTool.STATUS, 1) != null;
    }

    /** One-based IDs are stable within this plan, including repeated tools on distinct targets. */
    record PlanStep(int id, Action action, Integer prerequisite, Integer targetIndex) {
        // No user text, extracted entities or result identifiers in intermediate events.
        Map<String, Object> progress() {
            var data = new LinkedHashMap<String, Object>();
            data.put("stepId", id);
            data.put("tool", action.tool.id);
            data.put("dependsOn", action.dependsOn == null ? List.of() : List.of(action.dependsOn.id));
            data.put("requires", prerequisite == null ? List.of() : List.of(prerequisite));
            if (action.condition != null) data.put("condition", action.condition.name());
            if (targetIndex != null) data.put("targetIndex", targetIndex);
            return data;
        }
    }

    List<PlanStep> steps() {
        var result = new ArrayList<PlanStep>();
        boolean pair = comparison();
        for (var action : actions) {
            Integer prerequisite = null;
            if (action.dependsOn != null) {
                prerequisite = result.stream().filter(s -> s.action.tool == action.dependsOn
                                && java.util.Objects.equals(s.action.argument, action.argument))
                        .map(PlanStep::id).findFirst().orElseThrow(() -> new IllegalArgumentException("未找到前置步骤"));
            }
            Integer target = null;
            if (pair) target = actions.getFirst().argument.equals(action.argument) ? 1 : 2;
            result.add(new PlanStep(result.size() + 1, action, prerequisite, target));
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
