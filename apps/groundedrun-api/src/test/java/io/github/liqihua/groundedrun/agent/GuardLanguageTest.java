package io.github.liqihua.groundedrun.agent;

import org.junit.jupiter.api.Test;

import java.util.List;

import static io.github.liqihua.groundedrun.agent.AgentTool.*;
import static io.github.liqihua.groundedrun.agent.ExecutionRouter.Route.*;
import static io.github.liqihua.groundedrun.agent.HistoryCondition.*;
import static org.junit.jupiter.api.Assertions.*;

class GuardLanguageTest {
    private final TaskPlanner planner = new TaskPlanner(null, true);
    private final ExecutionRouter router = new ExecutionRouter(true);

    private TaskPlan direct(String text) {
        var plan = planner.plan(text);
        assertEquals(DIRECT, router.route(text, plan), text);
        assertTrue(plan.conditional());
        return plan;
    }

    @Test
    void aRestrictedDestinationNeverNarrowsTheEvidenceRequired() {
        var expected = direct("若《提货表.md》解析成功且《货架.txt》解析失败，查第二份的历史版本。");
        assertEquals(expected, direct("要是《提货表.md》解析过关了，而《货架.txt》解析没过，只看后者的版本清单。"));
        assertEquals(expected, direct("假若《提货表.md》解析顺利；但《货架.txt》解析报错，仅列第二个文件的修订清单。"));
        assertEquals(List.of(STATUS, STATUS, VERSIONS), expected.tools());
        assertEquals(List.of(1, 2), expected.steps().getLast().requires());
        assertEquals("货架.txt", expected.action(VERSIONS).argument());
    }

    @Test
    void failureBeforeOrAfterTheVerbAlwaysBelongsToTheCheckedFile() {
        var expected = direct("假如《审核表.md》解析失败，查看《清点册.txt》的版本历史。");
        for (var text : List.of("麻烦给我看一下《清点册.txt》的历版记录，条件是《审核表.md》没通过解析。",
                "《审核表.md》没通过解析就查《清点册.txt》版本记录。",
                "翻阅《清点册.txt》修订记录，要是《审核表.md》的解析结果为失败。",
                "《审核表.md》解析没过的话调取《清点册.txt》的历史版本。")) {
            assertEquals(expected, direct(text));
        }
        assertEquals(HistoryGuard.single(1, PARSE_FAILED), expected.action(VERSIONS).condition());
    }

    @Test
    void compoundStatesAndGroupQuantifiersRemainDistinct() {
        var both = direct("《设备.txt》解析已完成并且索引建好了才给出版本清单。");
        assertEquals(List.of(new HistoryGuard.Term(1, PARSE_READY), new HistoryGuard.Term(1, INDEX_READY)),
                both.action(VERSIONS).condition().terms());
        var any = direct("要是《仪表.md》和《支架.txt》二者中至少一份解析时出错，就把两份的版本历史都列一下。");
        assertEquals(HistoryGuard.Operator.ANY, any.action(VERSIONS).condition().operator());
        assertEquals(List.of(STATUS, STATUS, VERSIONS, VERSIONS), any.tools());
    }

    @Test
    void resolveCompletedStatesAndSeparateTheRevisionListFromSearch() {
        var reference = direct("若《钳工表.md》解析成功就查《工时.txt》历史版本。");
        for (var state : List.of("已经解析成功", "已通过解析", "解析已成功")) {
            assertEquals(reference, direct("请翻阅《工时.txt》版本历史，条件是《钳工表.md》" + state + "。"));
        }
        var group = direct("《钳工表.md》和《工时.txt》任何一份解析失败都要看两份的历史版本。");
        assertEquals(HistoryGuard.Operator.ANY, group.action(VERSIONS).condition().operator());
        var pipeline = planner.plan("找到《钳工表.md》，检查索引和版本清单，检索装夹工时，再查《车间简讯》同步情况。");
        assertEquals(List.of(DOCUMENTS, STATUS, VERSIONS, SEARCH, SYNC), pipeline.tools());
        assertEquals("装夹工时", pipeline.action(SEARCH).argument());
    }

    @Test
    void negatingAFailureIsNotProofOfSuccess() {
        for (var state : List.of("没有解析失败", "解析未失败", "没索引出错", "索引没有异常", "未解析失败")) {
            String text = "《加工单.md》" + state + "就看修订记录。";
            var plan = planner.plan(text);
            assertEquals(CLARIFY, router.route(text, plan), text);
            assertFalse(router.mayPlan(text, plan));
        }
    }

    @Test
    void restrictingTheReturnedFilesIsAnExplicitFilter() {
        var expected = direct("核对《工单.md》和《派料.txt》，仅对解析失败的文件查更新记录。");
        assertEquals(expected, direct("核对《工单.md》和《派料.txt》，仅给我解析失败文件的更新记录。"));
        assertEquals(expected, direct("《工单.md》《派料.txt》只给解析失败文档的更新记录。"));
        assertEquals(List.of(1), expected.steps().get(2).requires());
        assertEquals(List.of(2), expected.steps().get(3).requires());
    }

    @Test
    void anExplicitStopIsNotAnAlternateOperation() {
        var plan = direct("若《备件.txt》解析失败就查历史版本。");
        for (var stop : List.of("到此为止", "不再继续", "只报状态")) {
            assertEquals(plan, direct("若《备件.txt》解析失败就查历史版本，否则" + stop + "。"));
        }
    }

    @Test
    void incompleteStatesAndConflictingInstructionsStayClosed() {
        for (var text : List.of("要是《备件.txt》解析没完成就看修订历史。",
                "《备件.txt》索引还没建好就翻下版本清单。",
                "若《备件.txt》解析失败就看历史版本，否则重试。",
                "若《备件.txt》解析失败就看历史版本，否则停止并删除。",
                "调取《备件.txt》历史版本，条件是《报价单.md》解析成功且索引就绪。",
                "请查《备件.txt》修订轨迹，假如《报价单.md》没有解析失败。",
                "若《备件.txt》解析成功就看版本清单并删除。")) {
            var candidate = planner.plan(text);
            assertEquals(CLARIFY, router.route(text, candidate), text);
            assertFalse(router.mayPlan(text, candidate), text);
        }
    }
}
