package io.github.liqihua.groundedrun.agent;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static io.github.liqihua.groundedrun.agent.AgentTool.*;
import static org.junit.jupiter.api.Assertions.*;

class StructuredPlannerTest {
    private final StructuredPlanner planner = new StructuredPlanner(null, new ObjectMapper(), true, true);
    private static final String TASK = "翻出《课程安排》，分别核实解析和历史，用“补课时间”试搜，再查《教务系统》的同步。";
    private static final String RESULT = """
            {"document":"课程安排","status":true,"history":true,"query":"补课时间","source":"教务系统"}
            """;

    @Test
    void serverOwnsToolsAndDependencies() {
        var result = planner.validate(TASK, RESULT);
        assertTrue(new ExecutionRouter(true).valid(result));
        assertEquals(List.of(DOCUMENTS, STATUS, VERSIONS, SEARCH, SYNC), result.tools());
        assertEquals(DOCUMENTS, result.action(STATUS).dependsOn());
        assertEquals(1, result.steps().get(2).prerequisite());
        assertEquals("补课时间", result.action(SEARCH).argument());
        assertEquals("教务系统", result.action(SYNC).argument());
        assertEquals(result, planner.validate(TASK, RESULT.replace("教务系统", "《教务系统》")));
    }

    @Test
    void proposalCannotWidenScopeOrRewriteArguments() {
        for (String invalid : List.of("null", "{", "[]", RESULT + "{}", RESULT + "x".repeat(2048),
                RESULT.replace("{", "{\"tool\":\"getDocumentStatus\","),
                RESULT.replace("{", "\"illegal\""), RESULT.replace("{", "{\"status\":true,"),
                RESULT.replace("true", "1"), RESULT.replace("true", "false"),
                RESULT.replace("课程安排", "课程"), RESULT.replace("补课时间", "课程安排"),
                RESULT.replace("补课时间", ""), RESULT.replace("教务系统", "伪造来源"),
                RESULT.replace("课程安排", "12d00101-0220-0230-0444-000000000000"))) {
            assertNull(planner.validate(TASK, invalid), invalid);
        }
        assertNull(planner.validate(TASK.replace("《课程安排》", "《课程安排》和《作息表》"), RESULT));
        assertNull(planner.validate("课程安排的解析和历史", RESULT));
        String plain = "翻出课程安排，核实解析和历史，检索补课时间，再查教务系统的同步。";
        assertNotNull(planner.validate(plain, RESULT));
        assertNull(planner.validate(plain, RESULT.replace("课程安排", "教务系统").replace("source\":\"教务系统", "source\":\"课程安排")));
    }

    @Test
    void respectRoutingAndControls() {
        var router = new ExecutionRouter(true);
        assertTrue(router.mayPlan(TASK, TaskPlan.autonomous()));
        assertFalse(router.mayPlan("为什么" + TASK, TaskPlan.autonomous()));
        assertFalse(router.mayPlan(TASK, TaskPlan.single("rules", DOCUMENTS, "课程安排")));
        assertFalse(new ExecutionRouter(false).mayPlan(TASK, TaskPlan.autonomous()));
        assertTrue(new StructuredPlanner(null, new ObjectMapper(), false, true).scope(TASK).isEmpty());
        assertTrue(new StructuredPlanner(null, new ObjectMapper(), true, false).scope(TASK).isEmpty());
        for (String task : List.of("不要检索，" + TASK, "比较" + TASK, "查看《索引和历史》", "看看索引",
                TASK + " 12d00101-0220-0230-0444-000000000000")) assertTrue(planner.scope(task).isEmpty());
        assertEquals(List.of(DOCUMENTS, STATUS, VERSIONS),
                List.copyOf(planner.scope("查看《检索与同步》的解析和版本历史")));
    }
}
