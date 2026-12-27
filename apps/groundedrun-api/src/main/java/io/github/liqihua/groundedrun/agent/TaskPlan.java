package io.github.liqihua.groundedrun.agent;

import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

/** Actions are ordered. A null argument is chosen by ReactAgent. */
record TaskPlan(String mode, List<Action> actions) {
    record Action(AgentTool tool, String argument, AgentTool dependsOn) {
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

    boolean comparison() {
        return action(AgentTool.STATUS, 1) != null;
    }

    // No user text, extracted entities or result identifiers in intermediate events.
    Map<String, Object> progress(int count) {
        boolean pair = comparison();
        return Map.of("mode", mode, "toolCount", count, "steps", actions.stream().map(a -> {
            var dependencies = a.dependsOn == null ? List.of() : List.of(a.dependsOn.id);
            if (pair) return Map.of("tool", a.tool.id, "dependsOn", dependencies, "targetIndex",
                    a.argument.equals(actions.getFirst().argument) ? 1 : 2);
            return Map.of("tool", a.tool.id, "dependsOn", dependencies);
        }).toList());
    }

    String request(String task, ObjectMapper json) {
        if (actions.isEmpty()) return task;
        record Call(String name, Map<String, String> arguments) {}
        var calls = actions.stream().map(a -> new Call(a.tool.id,
                a.argument == null ? Map.of() : a.tool.arguments(a.argument))).toList();
        return task + "\n按顺序执行计划，补全缺少的参数：\n" + json.writeValueAsString(calls);
    }
}
