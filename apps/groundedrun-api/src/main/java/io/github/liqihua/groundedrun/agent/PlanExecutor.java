package io.github.liqihua.groundedrun.agent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Predicate;

/** A single run, serial and fail-closed. Observations and document bindings stay in ToolRuntime.Session. */
final class PlanExecutor {
    enum State { PENDING, RUNNING, SUCCEEDED, FAILED, SKIPPED, WAITING_USER }

    private final List<TaskPlan.PlanStep> steps;
    private final List<State> states;
    private final BiConsumer<String, Object> progress;

    PlanExecutor(List<TaskPlan.PlanStep> steps, BiConsumer<String, Object> progress) {
        this.steps = List.copyOf(steps);
        this.states = new ArrayList<>(Collections.nCopies(steps.size(), State.PENDING));
        this.progress = progress;
    }

    void execute(Function<TaskPlan.Action, State> invoke) {
        execute(invoke, action -> { throw new IllegalStateException("缺少条件判断"); });
    }

    void execute(Function<TaskPlan.Action, State> invoke, Predicate<TaskPlan.Action> matches) {
        boolean stopped = false;
        for (var step : steps) {
            if (states.get(step.id() - 1) != State.PENDING) throw new IllegalStateException("步骤已经执行");
            var prerequisite = step.prerequisite();
            if (stopped || prerequisite != null && states.get(prerequisite - 1) != State.SUCCEEDED) {
                transition(step, State.SKIPPED);
                stopped = true;
                continue;
            }
            if (step.action().condition() != null && !matches.test(step.action())) {
                transition(step, State.SKIPPED);
                continue;
            }
            transition(step, State.RUNNING);
            State result;
            try {
                result = invoke.apply(step.action());
            } catch (RunBudget.Exhausted exhausted) {
                transition(step, State.FAILED);
                for (int i = step.id(); i < steps.size(); i++) transition(steps.get(i), State.SKIPPED);
                throw exhausted;
            }
            transition(step, result);
            stopped = result != State.SUCCEEDED;
        }
    }

    private void transition(TaskPlan.PlanStep step, State state) {
        states.set(step.id() - 1, state);
        progress.accept("plan_step", Map.of("stepId", step.id(), "state", state.name()));
    }
}
