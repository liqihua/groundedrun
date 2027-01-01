package io.github.liqihua.groundedrun.agent;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class RunBudgetTest {
    private final AtomicLong nanos = new AtomicLong();

    private RunBudget budget(int calls, int input, int total) {
        return new RunBudget(new AgentLimits(calls, input, total, 1000, true), nanos::get);
    }

    @Test
    void exactLimitPermitsCurrentResultButStopsNextRequest() {
        var b = budget(2, 100, 150);
        b.beforeModel();
        b.completed(100, 2);
        assertNull(b.reason());
        assertThrows(RunBudget.Exhausted.class, b::beforeModel);
        assertEquals("input_tokens", b.reason());
        var cumulative = budget(3, 0, 150);
        cumulative.beforeModel();
        cumulative.completed(100, 20);
        cumulative.beforeModel();
        assertThrows(RunBudget.Exhausted.class, () -> cumulative.completed(30, 1));
        assertEquals("total_tokens", cumulative.reason());
    }

    @Test
    void aRequestCannotRaiseTheOperatorOrPlannerLimit() {
        var capped = budget(2, 100, 120);
        capped.restrict(7);
        assertEquals(2, capped.allowed());
        capped.restrict(1);
        capped.restrict(2);
        assertEquals(1, capped.allowed());
        capped.beforeModel();
        assertThrows(IllegalArgumentException.class, () -> capped.restrict(7));
        assertThrows(RunBudget.Exhausted.class, capped::beforeModel);
        assertEquals("model_calls", capped.reason());
    }

    @Test
    void missingUsageCannotResetBudget() {
        var b = budget(2, 0, 150);
        b.beforeModel();
        assertThrows(RunBudget.Exhausted.class, () -> b.completed(null, 15));
        assertThrows(RunBudget.Exhausted.class, b::beforeModel);
        assertEquals("missing_usage", b.reason());
        var off = budget(1, 0, 0);
        off.beforeModel();
        off.completed(null, null);
        assertThrows(RunBudget.Exhausted.class, off::beforeModel);
        assertEquals("model_calls", off.reason());
        assertThrows(RunBudget.Exhausted.class, budget(0, 0, 0)::beforeModel);
        assertThrows(IllegalArgumentException.class, () -> budget(8, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> budget(1, -1, 0));
    }

    @Test
    void timeIsSharedWithToolsAndPlanStops() {
        var b = budget(2, 100, 150);
        b.beforeModel();
        nanos.set(999_999_999);
        assertEquals(1, b.remainingMs());
        var states = new ArrayList<Object>();
        var plan = new TaskPlan("planned", List.of(new TaskPlan.Action(AgentTool.DOCUMENTS, "手册"),
                new TaskPlan.Action(AgentTool.STATUS, "手册", AgentTool.DOCUMENTS)));
        var executor = new PlanExecutor(plan.steps(), (name, data) -> states.add(((Map<?, ?>) data).get("state")));
        assertThrows(RunBudget.Exhausted.class, () -> executor.execute(action -> {
            nanos.incrementAndGet();
            b.remainingMs();
            return PlanExecutor.State.SUCCEEDED;
        }));
        assertEquals("timeout", b.reason());
        assertEquals(List.of("RUNNING", "FAILED", "SKIPPED"), states);
    }
}
