package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.agent.KnowledgeTools.Hit;
import io.github.liqihua.groundedrun.agent.ToolRuntime.Step;
import io.github.liqihua.groundedrun.retrieval.SupportQuestion;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static io.github.liqihua.groundedrun.agent.AgentTool.*;
import static org.junit.jupiter.api.Assertions.*;

class SupportPlanningTest {
    private final TaskPlanner planner = new TaskPlanner(null, true);
    private final ExecutionRouter router = new ExecutionRouter(true);

    @Test
    void directLookupPreservesTheQuestionAndDoesNotBindAQuotedOptionAsAFile() {
        for (String text : List.of("如果索引方式设为“轻量”，是否支持全文搜索？",
                "如何获取项目成员列表", "为什么部署后自定义变量没有生效？", "API 调用超时")) {
            var plan = planner.plan(text);
            assertTrue(plan.support(), text);
            assertEquals(List.of(SEARCH), plan.tools());
            assertEquals(text, plan.action(SEARCH).argument());
            assertEquals(ExecutionRouter.Route.DIRECT, router.route(text, plan));
            assertFalse(router.mayPlan(text, plan));
            assertFalse(plan.progress(1, "direct", plan.steps()).toString().contains(text));
        }
    }

    @Test
    void distinguishesRecoveryInstructionsFromAnUnexplainedIncident() {
        assertEquals("guide", planner.plan("部署失败后，怎样回滚应用？").mode());
        assertEquals("symptom", planner.plan("部署失败后，如何解决？").mode());
        assertEquals("symptom", planner.plan("接口调用后未返回数据").mode());
        assertEquals("guide", planner.plan("上传附件后，如何在另一个应用中读取该文件？").mode());
    }

    @Test
    void preservesOperationalScopeAndGuards() {
        for (String text : List.of("为什么《接口说明.md》搜不到？请检查索引状态。",
                "这份文档为什么解析失败？", "如果《合同.pdf》解析失败就查看历史版本",
                "索引成功才查版本记录，为什么？", "所有知识源的同步情况如何？",
                "不要检索正文，看看接口文档的版本历史", "最近上传的文件列表")) {
            assertFalse(planner.plan(text).support(), text);
        }
    }

    @Test
    void distinguishesAReportedFailureFromAnInstructionToConditionallyReadHistory() {
        String request = "\n目标文件是《用户指南.md》。请核实它的解析、索引状态和当前可检索版本。";
        for (String context : List.of("知识库异步处理失败后提示错误", "知识库上传.md文件报错")) {
            assertEquals(List.of(SEARCH), planner.plan(context).tools());
            var status = planner.plan(context + request);
            assertEquals(List.of(STATUS), status.tools());
            assertEquals("用户指南.md", status.action(STATUS).argument());
        }
        for (String prefix : List.of("只有知识库解析失败才查", "如果知识库解析失败", "知识库处理失败，不要查询")) {
            assertNotEquals(TaskPlan.single("rules", STATUS, "用户指南.md"), planner.plan(prefix + request));
        }
    }

    private static Step step(AgentTool tool, Object... items) {
        return new Step(1, tool.id, "ok", 10, "", List.of(items), false);
    }

    private static TaskVerifier.Finding review(TaskPlan plan, Step step) {
        return new TaskVerifier(plan, List.of(step), null).review();
    }

    @Test
    void emptyCatalogIsOnlyDefinitiveForAnExplicitList() {
        var list = step(DOCUMENTS);
        assertNull(review(TaskPlan.single("rules", DOCUMENTS, ""), list));
        assertEquals("partial", review(TaskPlan.single("rules", DOCUMENTS, "日志"), list).status());
        assertEquals("partial", review(TaskPlan.autonomous(), list).status());
        assertEquals("partial", review(TaskPlan.single("rules", SEARCH, "手册"), step(SEARCH)).status());
    }

    @Test
    void onlyVersionedRelevantPassagesCompleteLookupAndNeverProveACause() {
        var q = planner.plan("如何启用双因素认证？");
        String text = "在安全设置中启用双因素认证。";
        var hit = new Hit(UUID.randomUUID(), "手册.md", 2, "v2", "c", text);
        var finding = review(q, step(SEARCH, hit));
        assertEquals("completed", finding.status());
        assertTrue(finding.message().contains(text));
        for (var bad : List.of(step(SEARCH), step(DOCUMENTS),
                step(SEARCH, new Hit(hit.documentId(), hit.name(), 2, "v2", "", text)),
                step(SEARCH, new Hit(hit.documentId(), hit.name(), 2, "v2", "c", "如何配置员工薪酬。")))) {
            assertEquals("partial", review(q, bad).status());
        }
        var symptom = planner.plan("登录服务双因素认证失败");
        assertEquals("symptom", symptom.mode());
        assertEquals("partial", review(symptom, step(SEARCH, hit)).status());
        assertFalse(SupportQuestion.detect("如何通过 API 访问 SampleStore？").related("在 API 设置中开启访问开关。"));
        assertFalse(SupportQuestion.detect("索引选择“标准”后如何配置？").related("可以选择高级索引。"));
        assertFalse(SupportQuestion.detect("如何配置 X-40 设备？").related("配置 X-41 设备。"));
    }
}
