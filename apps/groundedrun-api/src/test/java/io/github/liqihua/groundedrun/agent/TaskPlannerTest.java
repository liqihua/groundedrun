package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.retrieval.LocalEmbeddings;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static io.github.liqihua.groundedrun.agent.AgentTool.*;
import static org.junit.jupiter.api.Assertions.*;

class TaskPlannerTest {
    private final TaskPlanner planner = new TaskPlanner(new IntentMatcher(new LocalEmbeddings() {
        @Override public float[] passage(String text) {
            throw new IllegalStateException("embedding unavailable");
        }
    }), true);

    @Test
    void distinguishesMetadataAndBusinessQuestions() {
        var versions = planner.plan("装机指南.pdf 出过几版？当前哪一版可以搜到？");
        assertEquals(List.of(STATUS, VERSIONS), versions.tools());
        assertEquals("装机指南.pdf", versions.action(STATUS).argument());
        var search = planner.plan("XZ-203 的电池能用多久？请搜一下相关段落。");
        assertEquals(List.of(SEARCH), search.tools());
        assertTrue(search.action(SEARCH).argument().contains("XZ-203"));
        assertEquals(List.of(DOCUMENTS), planner.plan("帮我找一下《索引规范.pdf》").tools());
        assertEquals("", planner.plan("最近上传的文件清单").action(DOCUMENTS).argument());
    }

    @Test
    void extractsIndependentTargetsAndKeepsProgressFreeOfArguments() {
        String task = "请找到维修说明，检查解析和索引，再检索 KQ-71 错误码验证命中版本。";
        var plan = planner.plan(task);
        assertEquals(List.of(DOCUMENTS, STATUS, SEARCH), plan.tools());
        assertEquals("维修说明", plan.action(DOCUMENTS).argument());
        assertEquals(DOCUMENTS, plan.action(STATUS).dependsOn());
        assertEquals("KQ-71 错误码", plan.action(SEARCH).argument());
        assertNull(plan.action(SEARCH).dependsOn());
        String progress = new ObjectMapper().writeValueAsString(plan.progress(3, "direct", plan.steps()));
        assertFalse(progress.contains("维修说明"));
        assertFalse(progress.contains("KQ-71"));
        assertTrue(plan.request(task, new ObjectMapper()).startsWith(task));
        assertEquals("运费", planner.plan("运费搜出来的还是旧标准，能查一下运价表更新后没生效的原因吗？")
                .action(SEARCH).argument());
    }

    @Test
    void keepsSourceScopeAndAllowsIndependentIntents() {
        var both = planner.plan("列出全部文件，同时查看所有知识源的同步情况");
        assertEquals(List.of(DOCUMENTS, SYNC), both.tools());
        assertEquals("", both.action(SYNC).argument());
        var one = planner.plan("帮忙查看技术周刊知识源的同步情况");
        assertEquals(List.of(SYNC), one.tools());
        assertEquals("技术周刊", one.action(SYNC).argument());
    }

    @Test
    void unresolvedOrConflictingRequestsUseTheOriginalAgent() {
        for (String task : List.of("排查一下", "查看文档状态", "对比 A.pdf 和 B.pdf", "查看《甲》和《乙》的版本",
                "x".repeat(300) + ".pdf 的索引状态")) {
            var plan = planner.plan(task);
            assertTrue(plan.actions().isEmpty(), task);
            assertEquals(task, plan.request(task, new ObjectMapper()));
        }
        assertTrue(new TaskPlanner(null, false).plan("检索报修条款").actions().isEmpty());
    }

    @Test
    void handlesPoliteRequestsAndQuantitiesWithoutBroadeningScope() {
        assertEquals("值班表.md", planner.plan("能麻烦您找一下值班表.md，再看看是否下架？")
                .action(DOCUMENTS).argument());
        assertEquals("售后政策", planner.plan("售后政策换成了新版，为什么还查到旧条款？")
                .action(DOCUMENTS).argument());
        var q = planner.plan("能找出 QP-9 适配器是几伏的吗？");
        assertEquals(List.of(SEARCH), q.tools());
        assertTrue(q.action(SEARCH).argument().contains("QP-9"));
        assertEquals("K-81 重置", planner.plan("用 K-81 重置试搜一下，验证命中").action(SEARCH).argument());
        assertEquals("客服中心", planner.plan("名为客服中心的来源同步成功了吗？").action(SYNC).argument());
        assertEquals(List.of(SYNC), planner.plan("列出所有知识源的同步结果").tools());
    }

    @Test
    void separatesPublicationFromActualSearchAndRecognizesOlderRevisions() {
        var version = planner.plan("值班手册.md 的版本记录呢？目前能检索的是哪一版？");
        assertEquals(List.of(STATUS, VERSIONS), version.tools());
        var verify = planner.plan("请找一下值班手册，看看以前的版本、索引情况，然后用电话表检索核对命中。");
        assertEquals(List.of(DOCUMENTS, STATUS, VERSIONS, SEARCH), verify.tools());
        assertEquals("电话表", verify.action(SEARCH).argument());
        var old = planner.plan("维修规程明明更新了，查故障提示怎么还是旧的？帮忙确认实际命中。");
        assertEquals("维修规程", old.action(DOCUMENTS).argument());
        assertEquals("故障提示", old.action(SEARCH).argument());
    }

    @Test
    void preservesNamedSyncScopeAndAsksForUnresolvedReferences() {
        for (String request : List.of("帮我确认售后周报这个知识源最近同步过没有。",
                "知识源售后周报的同步结果如何？", "请看看售后周报上次同步情况。")) {
            assertEquals("售后周报", planner.plan(request).action(SYNC).argument(), request);
        }
        assertEquals("", planner.plan("所有在线来源同步结果如何？").action(SYNC).argument());
        assertEquals("clarify", planner.plan("帮我看看这个知识源的同步状态").mode());
        assertEquals("clarify", planner.plan("这份文档解析成功了吗？").mode());
        assertEquals("clarify", planner.plan("它的版本历史呢？").mode());
    }

    @Test
    void separatesScopedSyncFromFileMetadataInEitherOrder() {
        var later = planner.plan("查《采购单.txt》的历史版本和解析状态，顺带看《合规平台》这个知识源的同步结果。");
        assertEquals(List.of(STATUS, VERSIONS, SYNC), later.tools());
        assertEquals("采购单.txt", later.action(STATUS).argument());
        assertEquals("合规平台", later.action(SYNC).argument());
        var first = planner.plan("查《合规平台》知识源的同步结果，然后检查《采购单.txt》的历史版本和解析状态。");
        assertEquals(List.of(SYNC, STATUS, VERSIONS), first.tools());
        assertEquals("合规平台", first.action(SYNC).argument());
        assertEquals("采购单.txt", first.action(VERSIONS).argument());
    }

    @Test
    void distinguishesTimeAndPolitenessFromImplicitNames() {
        for (String request : List.of("也麻烦确认合同中心最近一次同步情况", "也帮我看看合同中心的上次同步结果",
                "请问合同中心的最近一次同步成功了吗")) {
            assertEquals("合同中心", planner.plan(request).action(SYNC).argument(), request);
        }
        assertEquals("也门分部", planner.plan("也门分部最近一次同步了吗？").action(SYNC).argument());
    }

    @Test
    void comparisonsKeepBothTargetsWithoutLeakingNames() {
        var plan = planner.plan("对比《甲方手册.md》和《乙方手册.md》的历史版本及索引情况。");
        assertTrue(plan.comparison());
        assertEquals(List.of(STATUS, VERSIONS, STATUS, VERSIONS), plan.tools());
        for (AgentTool tool : List.of(STATUS, VERSIONS)) {
            assertEquals("甲方手册.md", plan.action(tool, 0).argument());
            assertEquals("乙方手册.md", plan.action(tool, 1).argument());
        }
        assertFalse(plan.progress(2, "direct", plan.steps()).toString().contains("手册"));
        assertTrue(planner.plan("分别查《甲.md》和《乙.md》的版本记录和索引。").comparison());
        assertTrue(planner.plan("《甲.md》和《乙.md》分别查看版本历史和解析状态。").comparison());
        assertFalse(planner.plan("对比 A.md 和 B.md 的正文").comparison());
        assertFalse(planner.plan("对比 A.md、 B.md 和 C.md 的索引与版本历史").comparison());
    }

    @Test
    void publicationDoesNotSwallowTheNextSearchClause() {
        for (String delimiter : List.of("，", "；", "。", ",")) {
            var plan = planner.plan("请找到《设备保养》，检查历史版本和哪版能检索" + delimiter
                    + "再检索皮带更换频率，最后确认《采购平台》的同步状态。");
            assertEquals(List.of(DOCUMENTS, STATUS, VERSIONS, SEARCH, SYNC), plan.tools());
            assertEquals("皮带更换频率", plan.action(SEARCH).argument());
            assertEquals("采购平台", plan.action(SYNC).argument());
        }
    }

    @Test
    void excludesNegatedOperationsFromTheCatalog() {
        assertEquals(List.of(DOCUMENTS), planner.plan("不要检索，列出文件").tools());
        assertEquals("不要查正文.md", planner.plan("检查《不要查正文.md》的索引").action(STATUS).argument());
        assertEquals(List.of(VERSIONS), planner.plan("不必检索原文，只查看《质检.xlsx》的版本记录。").tools());
        assertEquals(List.of(STATUS), planner.plan("请检查《培训.md》的状态和索引，不要查版本历史。").tools());
        assertEquals("clarify", planner.plan("不要搜正文，再搜原文").mode());
    }

    @Test
    void recognizesHistoricalQuestionsAndSeparatesDiscourseMarkersFromSourceNames() {
        for (String history : List.of("之前都有哪些版本", "过去有过什么版本", "前两次的版本", "前3次版本")) {
            var plan = planner.plan("看看《回访指南.txt》" + history + "，再核实索引，另外看一下合同中心这个来源同步了吗？");
            assertEquals(List.of(STATUS, VERSIONS, SYNC), plan.tools(), history);
            assertEquals("合同中心", plan.action(SYNC).argument());
        }
    }

    @Test
    void semanticClassificationRequiresConfidenceAndSeparation() {
        var model = new LocalEmbeddings() {
            @Override public float[] passage(String text) {
                if (text.equals("看细则") || text.contains("摘录")) return new float[]{1, 0, 0};
                if (text.equals("看什么")) return new float[]{1, 1, 0};
                if (text.equals("不相关")) return new float[]{0, 0, 1};
                return new float[]{0, 1, 0};
            }
        };
        var classifier = new TaskPlanner(new IntentMatcher(model), true);
        assertEquals(List.of(SEARCH), classifier.plan("看细则").tools());
        assertEquals("semantic", classifier.plan("看细则").mode());
        assertTrue(classifier.plan("看什么").actions().isEmpty());
        assertTrue(classifier.plan("不相关").actions().isEmpty());
    }
}
