package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.agent.ExecutionRouter.Route;
import io.github.liqihua.groundedrun.agent.TaskPlan.Action;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

import static io.github.liqihua.groundedrun.agent.AgentTool.*;
import static io.github.liqihua.groundedrun.agent.PlanExecutor.State.*;
import static org.junit.jupiter.api.Assertions.*;

class PlanExecutorTest {
    private final ExecutionRouter router = new ExecutionRouter(true);
    private final Action lookup = new Action(DOCUMENTS, "审批");
    private final Action status = new Action(STATUS, "审批", DOCUMENTS);
    private final Action history = new Action(VERSIONS, "审批", DOCUMENTS);
    private final TaskPlan plan = rules(lookup, status, history, new Action(SEARCH, "金额"), new Action(SYNC, "内网"));

    private TaskPlan rules(Action... actions) {
        return new TaskPlan("rules", List.of(actions));
    }

    @Test
    void routesOnlyBoundUnconditionalRules() {
        assertEquals(Route.DIRECT, router.route("查一下", plan));
        assertEquals(Route.REACT, new ExecutionRouter(false).route("查一下", plan));
        assertEquals(Route.REACT, router.route("如果解析正常再查正文", plan));
        assertEquals(Route.REACT, router.route("查一下", TaskPlan.autonomous()));
        assertEquals(Route.REACT, router.route("查一下", TaskPlan.single("semantic", SEARCH, null)));
        assertEquals(Route.REACT, router.route("查一下", rules(new Action(SEARCH, null))));
        assertEquals(Route.CLARIFY, router.route("这个文件呢", TaskPlan.single("clarify", STATUS, null)));
    }

    @Test
    void rejectsUnsafePlansBeforeInvokingAnything() {
        for (var invalid : List.of(rules(lookup, lookup), rules(status), rules(status, lookup),
                rules(lookup, new Action(STATUS, "其他", DOCUMENTS)), rules(new Action(SEARCH, "")),
                rules(new Action(STATUS, "a"), new Action(VERSIONS, "b")),
                rules(new Action(SEARCH, "x".repeat(513))), rules(lookup, status, history, history),
                rules(new Action(SEARCH, "a"), new Action(SEARCH, "b"), new Action(SEARCH, "c")),
                rules(lookup, status, history, history, history, history, lookup))) {
            assertEquals(Route.CLARIFY, router.route("检查", invalid), invalid.toString());
        }
    }

    @Test
    void distinctTargetsCanUseTheSameTool() {
        var compare = rules(new Action(STATUS, "a.txt"), new Action(VERSIONS, "a.txt"),
                new Action(STATUS, "b.txt"), new Action(VERSIONS, "b.txt"));
        assertEquals(Route.DIRECT, router.route("比较", compare));
        assertEquals(List.of(1, 1, 2, 2), compare.steps().stream().map(TaskPlan.PlanStep::targetIndex).toList());
        var calls = new ArrayList<Action>();
        var executor = new PlanExecutor(compare.steps(), (name, event) -> {});
        executor.execute(action -> { calls.add(action); return SUCCEEDED; });
        assertEquals(compare.actions(), calls);
        assertThrows(IllegalStateException.class, () -> executor.execute(action -> fail("replayed action")));
    }

    @Test
    void firstFailureOrAmbiguityStopsAllDispatchIncludingIndependentSteps() {
        for (var terminal : List.of(FAILED, WAITING_USER)) {
            var transitions = new ArrayList<String>();
            var executor = new PlanExecutor(plan.steps(), (name, event) -> {
                assertEquals("plan_step", name);
                var data = (Map<?, ?>) event;
                if ("SKIPPED".equals(data.get("state")))
                    assertEquals(terminal == WAITING_USER ? "WAITING_USER" : "PRIOR_FAILURE", data.get("reason"));
                else assertEquals(2, data.size());
                transitions.add(data.get("stepId") + "-" + data.get("state"));
            });
            executor.execute(action -> {
                assertEquals(lookup, action);
                return terminal;
            });
            assertEquals(List.of("1-RUNNING", "1-" + terminal, "2-SKIPPED", "3-SKIPPED",
                    "4-SKIPPED", "5-SKIPPED"), transitions);
        }
    }

    @Test
    void cancellationDoesNotRetryOrDispatchFurtherSteps() {
        var steps = plan.steps();
        assertEquals(1, steps.get(1).prerequisite());
        assertEquals(1, steps.get(2).prerequisite());
        assertNull(steps.get(3).prerequisite());
        var executor = new PlanExecutor(steps, (name, event) -> {});
        var calls = new ArrayList<Action>();
        assertThrows(CancellationException.class, () -> executor.execute(action -> {
            calls.add(action);
            if (action == status) throw new CancellationException();
            return SUCCEEDED;
        }));
        assertEquals(List.of(lookup, status), calls);
    }
}
