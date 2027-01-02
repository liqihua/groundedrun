package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.access.LibraryScope;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static io.github.liqihua.groundedrun.agent.AgentTool.*;
import static org.junit.jupiter.api.Assertions.*;

class PendingChoicesTest {
    private final ExecutionRouter router = new ExecutionRouter(true);
    private final TaskPlanner planner = new TaskPlanner(null, true);
    private final LibraryScope owner = new LibraryScope(UUID.randomUUID(), "reader", UUID.randomUUID(),
            UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
    private final UUID parent = UUID.randomUUID();
    private static final String PAIR = "检查《甲.md》和《乙.txt》，";
    private static final String TASK = PAIR + "如果解析失败就查它的历史版本。";

    @Test
    void offerOnlyWhenTheConditionAndBothTargetsAreUnambiguous() {
        var pending = new PendingChoices(router);
        for (var task : List.of(PAIR + "如果解析失败就查它的历史版本，否则查原文。",
                PAIR + "如果解析失败或索引就绪就查它的历史版本。",
                PAIR + "如果解析失败就不要查它的历史版本。",
                PAIR + "如果解析中就查它的历史版本。",
                PAIR + "如果前者解析失败就查它的历史版本。",
                PAIR + "如果解析失败就查它的历史版本并下架。",
                TASK.replace("甲.md", "甲"), TASK.replace("甲.md", "乙.TXT"))) {
            var candidate = planner.plan(task);
            assertEquals(ExecutionRouter.Route.CLARIFY, router.route(task, candidate), task);
            assertNull(pending.offer(owner, parent, candidate, List.of()), task);
        }
        // Repeated identical names already mean one document in the grammar, never a pair.
        var repeated = planner.plan(TASK.replace("甲.md", "乙.txt"));
        assertEquals(List.of(STATUS, VERSIONS), repeated.tools());
        assertNull(pending.offer(owner, parent, repeated, List.of()));
        assertNull(new PendingChoices(new ExecutionRouter(false)).offer(owner, parent, planner.plan(TASK), List.of()));
    }

    @Test
    void expiredChoiceCannotResumeEvenBeforeScheduledCleanup() {
        var clock = new Clock() {
            Instant now = Instant.EPOCH;
            public ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
            public Instant instant() { return now; }
        };
        var pending = new PendingChoices(router, clock);
        var prompt = pending.offer(owner, parent, planner.plan(TASK), List.of());
        assertEquals(clock.instant().plusSeconds(600), prompt.expiresAt());
        clock.now = prompt.expiresAt();
        assertThrows(ResponseStatusException.class, () -> pending.take(owner, parent, "EACH", Set.of(STATUS, VERSIONS)));
    }

    @Test
    void selectedIndexPredicateNeverBecomesParseFailureOrChangesPolarity() {
        for (var condition : HistoryCondition.values()) {
            var pending = new PendingChoices(router);
            var candidate = planner.plan(TASK.replace("解析失败", condition.label));
            assertFalse(router.mayPlan(TASK, candidate));
            var prompt = pending.offer(owner, parent, candidate, List.of());
            assertTrue(prompt.options().stream().allMatch(o -> o.label().contains(condition.label)));
            var selected = pending.take(owner, parent, "SECOND", Set.of(STATUS, VERSIONS)).plan();
            assertEquals(List.of(STATUS, STATUS, VERSIONS), selected.tools());
            assertEquals("乙.txt", selected.action(VERSIONS).argument());
            assertEquals(HistoryGuard.single(2, condition), selected.action(VERSIONS).condition());
        }
    }
}
