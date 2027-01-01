package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.agent.KnowledgeTools.FileInfo;
import io.github.liqihua.groundedrun.agent.KnowledgeTools.Status;
import io.github.liqihua.groundedrun.agent.TaskPlan.Action;
import io.github.liqihua.groundedrun.agent.ToolRuntime.Step;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static io.github.liqihua.groundedrun.agent.AgentTool.*;
import static io.github.liqihua.groundedrun.agent.ExecutionRouter.Route.*;
import static io.github.liqihua.groundedrun.agent.HistoryCondition.*;
import static org.junit.jupiter.api.Assertions.*;

class ConditionalPlanTest {
    private final TaskPlanner planner = new TaskPlanner(null, true);
    private final ExecutionRouter router = new ExecutionRouter(true);
    private final FileInfo doc = new FileInfo(UUID.randomUUID(), "交付说明.md", "upload", null, false);

    private Step status(String parse, String index) {
        return new Step(1, STATUS.id, "ok", 1, "", List.of(new Status(doc, 2, 1, parse, index, 0, 0)), false);
    }

    @Test
    void guardIsTypedAndDependsOnTheObservedStatus() {
        var cases = Map.of(
                "看《交付说明.md》解析状态，若没解析成功才查历史版本。", PARSE_FAILED,
                "仅当《交付说明.md》解析成功时，再列修订记录。", PARSE_READY,
                "核对《交付说明.md》的索引，如果失败再看版本历史。", INDEX_FAILED,
                "检查《交付说明.md》，索引就绪后查看版本记录。", INDEX_READY);
        cases.forEach((task, expected) -> {
            var plan = planner.plan(task);
            assertEquals(DIRECT, router.route(task, plan));
            assertEquals(List.of(STATUS, VERSIONS), plan.tools());
            assertEquals(HistoryGuard.single(1, expected), plan.action(VERSIONS).condition());
            var metadata = plan.steps().getLast().progress();
            assertEquals(List.of(1), metadata.get("requires"));
            assertEquals(expected.name(), metadata.get("condition"));
            assertFalse(metadata.toString().contains(doc.name()));
            assertEquals(CLARIFY, new ExecutionRouter(false).route(task, plan));
        });
        var lookup = planner.plan("先找《交付》，如果解析失败再查历史版本");
        assertEquals(List.of(DOCUMENTS, STATUS, VERSIONS), lookup.tools());
        assertEquals(2, lookup.steps().getLast().prerequisite());
        assertTrue(router.valid(lookup));
        assertFalse(router.valid(new TaskPlan("rules", List.of(new Action(STATUS, "A"),
                new Action(VERSIONS, "B", STATUS, HistoryGuard.single(1, PARSE_FAILED))))));
        assertFalse(router.valid(new TaskPlan("rules", List.of(new Action(STATUS, "A"),
                new Action(SEARCH, "A", STATUS, HistoryGuard.single(1, PARSE_FAILED))))));
    }

    @Test
    void unmatchedAndUnknownConditionsCannotCallOrRepairHistory() {
        var plan = planner.plan("检查《交付说明.md》的解析情况，若失败才查看修订记录。");
        for (var parse : List.of("ready", "pending", "unrecognized", "failed")) {
            var check = new TaskVerifier(plan, List.of(status(parse, "ready")), null);
            var invoked = new ArrayList<AgentTool>();
            var states = new ArrayList<Object>();
            new PlanExecutor(plan.steps(), (name, e) -> states.add(((Map<?, ?>) e).get("state")))
                    .execute(action -> {
                        invoked.add(action.tool());
                        return PlanExecutor.State.SUCCEEDED;
                    }, action -> {
                        assertEquals(List.of(STATUS), invoked);
                        return check.decision(action) == Decision.MATCH;
                    });
            if ("failed".equals(parse)) {
                assertEquals(List.of(STATUS, VERSIONS), invoked);
                assertEquals("partial", check.review().status()); // status alone cannot prove the selected branch
            } else {
                assertEquals(List.of(STATUS), invoked);
                assertEquals("SKIPPED", states.getLast());
                assertEquals("ready".equals(parse) ? "completed" : "partial", check.review().status());
            }
        }
        assertEquals(Decision.UNKNOWN, INDEX_READY.evaluate(null));
        assertEquals(Decision.UNKNOWN, INDEX_READY.evaluate(new Status(doc, 3, 1, "ready", "pending", 0, 0)));
        assertEquals(Decision.MATCH, INDEX_FAILED.evaluate(new Status(doc, 3, 1, "ready", "failed", 0, 0)));
    }

    @Test
    void ambiguousBranchesAndUnsupportedConditionsDoNotOpenModelTools() {
        for (String task : List.of("如果《交付说明》解析失败且索引失败再看历史版本",
                "如果《交付说明》解析成功则停止，否则查看版本历史",
                "若《交付说明》解析失败，查《另一份》的修订记录",
                "查《交付说明》解析情况，如果失败不要查历史版本",
                "如果《交付说明》解析中，才查修订记录")) {
            assertEquals(CLARIFY, router.route(task, planner.plan(task)), task);
        }
        var plain = planner.plan("查看《如果解析失败.md》的历史版本");
        assertFalse(plain.conditional());
        assertEquals(List.of(VERSIONS), plain.tools());
    }

    @Test
    void colloquialDocumentAndSourceNamesStayInTheirOwnSlots() {
        for (String task : List.of("将零件那份查出来，看看索引。", "文件名中包含零件，帮忙检查解析。",
                "文档叫零件之类的，先找找再看版本历史。")) {
            var plan = planner.plan(task);
            assertEquals("零件", plan.action(DOCUMENTS).argument(), task);
            assertEquals(DOCUMENTS, plan.actions().getLast().dependsOn());
        }
        var catalog = planner.plan("先找到《北区明细》，检查索引和历次版本，顺手查车间快报最近的同步情况。");
        assertEquals("车间快报", catalog.action(SYNC).argument());
        assertEquals("北区明细", catalog.action(DOCUMENTS).argument());
        for (String request : List.of("想查的是车间快报的同步情况。", "车间快报那边的数据最近同步了吗？",
                "车间快报上次把数据拉过来了吗？我想知道同步情况。"))
            assertEquals("车间快报", planner.plan(request).action(SYNC).argument());
        assertEquals("clarify", planner.plan("查一下那个知识源的同步情况。").mode());
        assertEquals("", planner.plan("在线知识源最近同步得怎么样，有失败的吗？").action(SYNC).argument());
    }
}
