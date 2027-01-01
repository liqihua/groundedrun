package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.agent.KnowledgeTools.*;
import io.github.liqihua.groundedrun.agent.ToolRuntime.Step;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static io.github.liqihua.groundedrun.agent.AgentTool.*;
import static org.junit.jupiter.api.Assertions.*;

class TaskVerifierTest {
    private final FileInfo file = new FileInfo(UUID.randomUUID(), "值班手册.md", "upload", null, false);
    private final Step metadata = step(STATUS, new Status(file, 2, 1, "failed", "pending", 0, 0));
    private final Step history = step(VERSIONS, new Revision(file.documentId(), file.name(), UUID.randomUUID(), 2, null, "failed"));
    private final Hit hit = hit(file.documentId(), 1);

    private Hit hit(UUID document, int version) {
        return new Hit(document, file.name(), version, "revision", "chunk", "值班");
    }

    private Step step(AgentTool tool, Object... items) {
        return new Step(1, tool.id, "ok", 10, "", List.of(items), false);
    }

    private TaskVerifier review(Step... steps) {
        var plan = new TaskPlan("rules", List.of(new TaskPlan.Action(STATUS, file.name()),
                new TaskPlan.Action(VERSIONS, file.name()), new TaskPlan.Action(SEARCH, "值班")));
        return new TaskVerifier(plan, List.of(steps), null);
    }

    @Test
    void validatesActualTopHitAgainstPublishedVersionNotNewestVersion() {
        assertNull(review(metadata, history, step(SEARCH, hit)).review());
        for (Step search : List.of(step(SEARCH), step(SEARCH, hit(file.documentId(), 2)),
                step(SEARCH, hit(UUID.randomUUID(), 1), hit))) {
            assertEquals("partial", review(metadata, history, search).review().status());
        }
    }

    @Test
    void repeatedToolMustProvideBothHistoriesWithTheRightIdentities() {
        var guide = new FileInfo(UUID.randomUUID(), "使用指南.txt", "upload", null, false);
        var plan = new TaskPlan("rules", List.of(new TaskPlan.Action(STATUS, file.name()),
                new TaskPlan.Action(VERSIONS, file.name()), new TaskPlan.Action(STATUS, guide.name()),
                new TaskPlan.Action(VERSIONS, guide.name())));
        var status2 = step(STATUS, new Status(guide, 2, 1, "failed", "pending", 0, 0));
        var history2 = step(VERSIONS, new Revision(guide.documentId(), guide.name(), UUID.randomUUID(), 2, null, "failed"));
        var check = new TaskVerifier(plan, List.of(metadata, history, status2), null);
        assertEquals(List.of(plan.actions().getLast()), check.missing());
        assertEquals("partial", new TaskVerifier(plan, List.of(metadata, history, status2, history), null).review().status());
        assertNull(new TaskVerifier(plan, List.of(metadata, status2, history, history2), null).review());
    }

    @Test
    void detectsOmissionsAndConcurrentVersionChanges() {
        var check = review(metadata, step(SEARCH, hit));
        assertEquals(VERSIONS, check.missing().getFirst().tool());
        assertEquals("partial", check.review().status());
        var newer = step(VERSIONS, new Revision(file.documentId(), file.name(), UUID.randomUUID(), 3, null, "ready"));
        assertEquals("partial", review(metadata, newer, step(SEARCH, hit)).review().status());
    }
}
