package io.github.liqihua.groundedrun.agent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;

/** A single run, serial and fail-closed. Observations and document bindings stay in ToolRuntime.Session. */
final class PlanExecutor {
    enum State { PENDING, RUNNING, SUCCEEDED, FAILED, SKIPPED, WAITING_USER }

    enum Skip { CONDITION_FALSE, UNKNOWN_STATE, WAITING_USER, PRIOR_FAILURE, BUDGET }

    private final BiConsumer<TaskPlan.PlanStep, Skip> skipped;
    private final List<TaskPlan.PlanStep> steps;
    private final List<State> states;
    private final BiConsumer<String, Object> progress;

    PlanExecutor(List<TaskPlan.PlanStep> steps, BiConsumer<String, Object> progress) {
        this(steps, progress, (step, reason) -> {});
    }

    PlanExecutor(List<TaskPlan.PlanStep> steps, BiConsumer<String, Object> progress,
                 BiConsumer<TaskPlan.PlanStep, Skip> skipped) {
        this.skipped = skipped;
        this.steps = List.copyOf(steps);
        this.states = new ArrayList<>(Collections.nCopies(steps.size(), State.PENDING));
        this.progress = progress;
    }

    void execute(Function<TaskPlan.Action, State> invoke) {
        execute(invoke, action -> { throw new IllegalStateException("缺少条件判断"); });
    }

    void execute(Function<TaskPlan.Action, State> invoke, Function<TaskPlan.Action, HistoryCondition.Decision> evaluate) {
        Skip stopped = null;
        for (var step : steps) {
            if (states.get(step.id() - 1) != State.PENDING) throw new IllegalStateException("步骤已经执行");
            if (stopped == null && step.requires().stream().anyMatch(id -> states.get(id - 1) != State.SUCCEEDED))
                stopped = Skip.PRIOR_FAILURE;
            if (stopped != null) {
                skip(step, stopped);
                continue;
            }
            if (step.action().condition() != null) {
                var decision = evaluate.apply(step.action());
                if (decision != HistoryCondition.Decision.MATCH) {
                    skip(step, decision == HistoryCondition.Decision.SKIP ? Skip.CONDITION_FALSE : Skip.UNKNOWN_STATE);
                    continue;
                }
            }
            transition(step, State.RUNNING);
            State result;
            try {
                result = invoke.apply(step.action());
            } catch (RunBudget.Exhausted exhausted) {
                transition(step, State.FAILED);
                for (int i = step.id(); i < steps.size(); i++) skip(steps.get(i), Skip.BUDGET);
                throw exhausted;
            }
            transition(step, result);
            if (result != State.SUCCEEDED) stopped = result == State.WAITING_USER ? Skip.WAITING_USER : Skip.PRIOR_FAILURE;
        }
    }

    private void skip(TaskPlan.PlanStep step, Skip reason) {
        skipped.accept(step, reason);
        states.set(step.id() - 1, State.SKIPPED);
        progress.accept("plan_step", Map.of("stepId", step.id(), "state", State.SKIPPED.name(), "reason", reason.name()));
    }

    private void transition(TaskPlan.PlanStep step, State state) {
        states.set(step.id() - 1, state);
        progress.accept("plan_step", Map.of("stepId", step.id(), "state", state.name()));
    }
}
