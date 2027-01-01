package io.github.liqihua.groundedrun.agent;

import org.junit.jupiter.api.Test;

import java.util.List;

import static io.github.liqihua.groundedrun.agent.AgentTool.*;
import static io.github.liqihua.groundedrun.agent.ExecutionRouter.Route.*;
import static io.github.liqihua.groundedrun.agent.HistoryCondition.*;
import static io.github.liqihua.groundedrun.agent.HistoryGuard.Operator.*;
import static org.junit.jupiter.api.Assertions.*;

class HistorySelectionTest {
    private final TaskPlanner planner = new TaskPlanner(null, true);
    private final ExecutionRouter router = new ExecutionRouter(true);
    private static final String PAIR = "《版本历史.md》和《索引失败.txt》";

    private TaskPlan direct(String task) {
        var plan = planner.plan(task);
        assertEquals(DIRECT, router.route(task, plan), task);
        assertTrue(plan.conditional(), task);
        assertFalse(router.mayPlan(task, plan), task);
        assertEquals(CLARIFY, new ExecutionRouter(false).route(task, plan));
        return plan;
    }

    @Test
    void selectOnlyMatchingFilesWithoutAskingTheModel() {
        for (String suffix : List.of("仅调出解析失败文件的历史版本", "只调出解析失败的文档的修订历史",
                "并仅提取解析失败文件的修改记录", "解析失败的才需要查它的历史版本",
                "解析失败的再进行历史版本的查询", "解析失败的则查其修订记录")) {
            var plan = direct("逐份核对" + PAIR + "，" + suffix + "。");
            assertEquals(List.of(STATUS, STATUS, VERSIONS, VERSIONS), plan.tools());
            assertEquals(PARSE_FAILED, plan.perFileCondition());
            assertEquals(List.of(1), plan.steps().get(2).requires());
            assertEquals(List.of(2), plan.steps().get(3).requires());
        }
        assertEquals(INDEX_READY, direct("核对" + PAIR + "，仅调出索引就绪文件的修订历史。").perFileCondition());
        assertEquals(INDEX_READY, direct("逐一检查" + PAIR + "，索引就绪的才查看其版本历史。").perFileCondition());
        assertEquals(PARSE_READY, direct("逐个检查" + PAIR + "，只调出解析成功文件的版本记录。").perFileCondition());
    }

    @Test
    void sequenceAloneDoesNotAuthorizePerFileExecution() {
        for (String task : List.of("逐一核对" + PAIR + "，解析成功后再查阅其历史版本。",
                "逐份确认" + PAIR + "的索引情况，索引就绪后才进行版本历史查询。")) {
            var pending = planner.plan(task);
            assertEquals(CLARIFY, router.route(task, pending));
            assertTrue(router.mayPlan(task, pending), task);
            assertNotNull(pending.perFileCondition());
        }
    }

    @Test
    void twoFieldsWithASharedOutcomeStillRequireBoth() {
        var explicit = direct("《验收.md》解析成功且索引就绪后，列出历史版本。");
        for (String condition : List.of("解析和索引成功", "索引与解析均正常", "解析及索引已成功")) {
            assertEquals(explicit, direct("《验收.md》的" + condition + "后，方可查询其修订历史。"));
        }
        assertEquals(ANY, direct("若《验收.md》解析或索引成功，查看版本记录。")
                .action(VERSIONS).condition().operator());
    }

    @Test
    void theStatusOwnerAndTheHistoryOwnerRemainDistinct() {
        var expected = direct("若《甲.txt》解析成功，请查《乙.md》的历史版本。");
        assertEquals(expected, direct("请列出《甲.txt》通过解析后的《乙.md》的修订记录。"));
        assertEquals(expected, direct("核实《甲.txt》是否通过解析，若通过，则列出《乙.md》的更新记录。"));
        assertEquals(expected, direct("请查《乙.md》的历史版本，前提是《甲.txt》解析成功。"));
        assertEquals(HistoryGuard.single(1, PARSE_FAILED),
                direct("核实《甲.txt》是否通过解析，若未通过，查《乙.md》的历史版本。").action(VERSIONS).condition());
        assertEquals(HistoryGuard.single(1, INDEX_FAILED),
                direct("核实《甲.txt》是否通过索引，若失败，查《乙.md》的历史版本。").action(VERSIONS).condition());
    }

    @Test
    void trailingConditionsUseTheSameChecksAsLeadingOnes() {
        var both = direct("若" + PAIR + "均解析失败，查两份的历史版本。");
        assertEquals(both, direct("请将" + PAIR + "的修订历史列出，若两者解析失败。"));
        assertEquals(List.of(1, 2), both.steps().get(2).requires());
        assertEquals(List.of(1, 2), both.steps().get(3).requires());
        var either = direct("若" + PAIR + "有一份索引失败，列出各自的历史版本。");
        assertEquals(either, direct("请列出" + PAIR + "的修订记录，如果其中任意一份索引失败。"));
        assertEquals(ANY, either.action(VERSIONS).condition().operator());
        assertEquals(HistoryGuard.single(1, INDEX_READY),
                direct("请查《甲.txt》的历史版本，若其索引就绪。").action(VERSIONS).condition());
    }

    @Test
    void ambiguousOrConflictingScopesNeverFallBackToAnUnconditionalRead() {
        for (String task : List.of("请列出" + PAIR + "的修订历史，若解析失败。",
                "请列出" + PAIR + "的修订历史，若两者解析失败或索引就绪。",
                "请列出" + PAIR + "的修订历史，若其中一份解析失败就查另一份。",
                "请将" + PAIR + "的历史版本列出，若两者解析失败，否则查原文。",
                "请列出" + PAIR + "的历史版本，若两者解析失败，再看《丙.md》的版本记录。",
                "请查《甲.txt》的历史版本，若其索引处理中。",
                "请查《甲.txt》的历史版本，若其解析失败，不要执行。",
                "《甲.txt》解析和索引未成功时查看历史版本。",
                "若非《甲.txt》解析和索引成功，才查看历史版本。",
                "逐个核对" + PAIR + "，其中《索引失败.txt》解析成功的才查其历史版本。",
                "逐个核对" + PAIR + "，解析失败的才查所有文件的修订记录。",
                "逐个核对" + PAIR + "，解析失败的才查两份的历史版本。",
                "逐个核对" + PAIR + "，只有前者解析成功的才查其版本历史。",
                "逐个核对" + PAIR + "，仅调出解析失败文件和全部文件的修订历史。")) {
            var plan = planner.plan(task);
            assertEquals(CLARIFY, router.route(task, plan), task);
            assertFalse(router.mayPlan(task, plan), task);
        }
    }
}
