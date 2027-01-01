package io.github.liqihua.groundedrun.agent;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Set;

import static io.github.liqihua.groundedrun.agent.AgentTool.*;
import static io.github.liqihua.groundedrun.agent.ExecutionRouter.Route.*;
import static io.github.liqihua.groundedrun.agent.HistoryCondition.*;
import static org.junit.jupiter.api.Assertions.*;

class HybridPlannerTest {
    private final TaskPlanner rules = new TaskPlanner(null, true);
    private final ExecutionRouter router = new ExecutionRouter(true);
    private final StructuredPlanner verifier = new StructuredPlanner(null, new ObjectMapper(), true, true);
    private static final String REQUEST = "逐一核对《验收单.md》和《试验卡.txt》的解析状态，如发现解析失败，查其修订记录。";
    private static final String VALID = "{\"范围\":\"逐份\",\"条件\":\"解析失败\"}";

    @Test
    void onlyOneExactTypedShapeCanBeConfirmed() {
        var candidate = rules.plan(REQUEST);
        assertEquals(PARSE_FAILED, candidate.perFileCondition());
        assertEquals(CLARIFY, router.route(REQUEST, candidate));
        assertTrue(router.mayPlan(REQUEST, candidate));
        assertFalse(new ExecutionRouter(false).mayPlan(REQUEST, candidate));
        assertEquals(Set.of(STATUS, VERSIONS), verifier.scope(REQUEST, candidate));
        var plan = verifier.validateGuard(candidate, VALID);
        assertTrue(router.valid(plan));
        assertEquals("planned", plan.mode());
        assertEquals(List.of(STATUS, STATUS, VERSIONS, VERSIONS), plan.tools());
        assertEquals(List.of("验收单.md", "试验卡.txt", "验收单.md", "试验卡.txt"),
                plan.actions().stream().map(TaskPlan.Action::argument).toList());
        assertEquals(List.of(1), plan.steps().get(2).requires());
        assertEquals(List.of(2), plan.steps().get(3).requires());
        assertEquals(candidate.actions(), plan.actions());
        assertNull(verifier.validateGuard(plan, VALID));
        for (var disabled : List.of(new StructuredPlanner(null, new ObjectMapper(), false, true),
                new StructuredPlanner(null, new ObjectMapper(), true, false))) {
            assertTrue(disabled.scope(REQUEST, candidate).isEmpty());
            assertNull(disabled.validateGuard(candidate, VALID));
        }
    }

    @Test
    void failClosedOnContradictionsAndInvalidResponses() {
        var candidate = rules.plan(REQUEST);
        for (var response : List.of("null", "[]", "{", VALID + "{}", VALID + " ".repeat(2048),
                VALID.replace("逐份", "两份"), VALID.replace("逐份", "不确定"),
                VALID.replace("解析失败", "解析成功"), VALID.replace("解析失败", "索引失败"),
                VALID.replace("{", "{\"范围\":\"逐份\","), VALID.replace("{", "{\"tool\":\"searchKnowledge\","),
                VALID.replace("\"解析失败\"", "true"), VALID.replace("条件", "documentId"))) {
            assertNull(verifier.validateGuard(candidate, response));
        }
        var bad = new TaskPlan("scope", List.of(candidate.actions().get(0), candidate.actions().get(1),
                candidate.actions().get(2), new TaskPlan.Action(VERSIONS, "试验卡.txt", STATUS,
                HistoryGuard.single(1, PARSE_FAILED))));
        assertFalse(router.mayPlan(REQUEST, bad));
        assertNull(verifier.validateGuard(bad, VALID));
        assertFalse(router.valid(new TaskPlan("planned", bad.actions())));
    }

    @Test
    void explicitFiltersAndSharedPredicatesStayOnRules() {
        for (String request : List.of("对比《验收单.md》和《试验卡.txt》的解析状态和修订记录，分析原因。",
                "请协助核对《验收单.md》和《试验卡.txt》的索引状态及历史版本。",
                "检查《验收单.md》和《试验卡.txt》，只对解析失败的文档列出修订记录。",
                "若《验收单.md》与《试验卡.txt》均解析成功，再列出各自的各次版本信息。",
                "如果《验收单.md》解析失败，列出《试验卡.txt》的版本记录。")) {
            var plan = rules.plan(request);
            assertEquals(DIRECT, router.route(request, plan), request);
            assertFalse(router.mayPlan(request, plan));
        }
    }

    @Test
    void aFollowUpCanInheritTheFieldButNotThePolarity() {
        for (String clause : List.of("是否解析成功，如未成功", "解析状态，如未能成功", "是否解析正常，若失败",
                "解析是否成功，如果失败", "是否解析成功，如果没成功")) {
            String task = "核实《验收单.md》" + clause + "，就查《试验卡.txt》的版本历史。";
            var plan = rules.plan(task);
            assertEquals(DIRECT, router.route(task, plan), task);
            assertEquals(HistoryGuard.single(1, PARSE_FAILED), plan.action(VERSIONS).condition());
            assertEquals("试验卡.txt", plan.action(VERSIONS).argument());
        }
        String task = "检查《验收单.md》和《试验卡.txt》是否索引就绪，若前者失败而后者就绪，查各自的版本历史。";
        var plan = rules.plan(task);
        assertEquals(DIRECT, router.route(task, plan));
        assertEquals(List.of(new HistoryGuard.Term(1, INDEX_FAILED), new HistoryGuard.Term(2, INDEX_READY)),
                plan.action(VERSIONS).condition().terms());
    }

    @Test
    void conditionRecognitionPrecedesHistorySynonyms() {
        for (String request : List.of("若《验收单.md》解析无误，查《试验卡.txt》的修改记录。",
                "如果《验收单.md》解析没问题，就给我《试验卡.txt》的更新日志。")) {
            var plan = rules.plan(request);
            assertEquals(DIRECT, router.route(request, plan));
            assertEquals(HistoryGuard.single(1, PARSE_READY), plan.action(VERSIONS).condition());
            assertEquals("试验卡.txt", plan.action(VERSIONS).argument());
        }
        String unsupported = "若《验收单.md》解析成功，就调出《试验卡.txt》的过往痕迹。";
        var plan = rules.plan(unsupported);
        assertEquals(CLARIFY, router.route(unsupported, plan));
        assertFalse(router.mayPlan(unsupported, plan));
        String shared = "请检查《验收单.md》和《试验卡.txt》的索引情况，若前者失败而后者就绪，检索前者的版本记录。";
        var comparison = rules.plan(shared);
        assertEquals(DIRECT, router.route(shared, comparison));
        assertEquals(List.of(1, 2), comparison.action(VERSIONS).condition().targets());
    }

    @Test
    void unsupportedBranchesDoNotGoToEitherModel() {
        for (String task : List.of("若《验收单.md》解析成功且《试验卡.txt》解析失败，列出它的历史版本。",
                "逐个检查《验收单.md》和《试验卡.txt》，如果解析失败不要查看历史版本。",
                "逐个检查《验收单.md》和《试验卡.txt》，如果解析失败，查其历史版本和原文。",
                "逐一核对《验收单.md》和《试验卡.txt》，若解析失败查其历史版本，否则检索客户名单。",
                "逐个检查《验收单》和《试验卡》，解析成功时查其历史版本。")) {
            var plan = rules.plan(task);
            assertEquals(CLARIFY, router.route(task, plan), task);
            assertFalse(router.mayPlan(task, plan), task);
        }
    }
}
