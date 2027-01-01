package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.agent.KnowledgeTools.FileInfo;
import io.github.liqihua.groundedrun.agent.KnowledgeTools.Revision;
import io.github.liqihua.groundedrun.agent.KnowledgeTools.Status;
import io.github.liqihua.groundedrun.agent.TaskPlan.Action;
import io.github.liqihua.groundedrun.agent.ToolRuntime.Step;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static io.github.liqihua.groundedrun.agent.AgentTool.*;
import static io.github.liqihua.groundedrun.agent.ExecutionRouter.Route.*;
import static io.github.liqihua.groundedrun.agent.HistoryCondition.*;
import static io.github.liqihua.groundedrun.agent.HistoryCondition.Decision.*;
import static org.junit.jupiter.api.Assertions.*;

class HistoryGuardTest {
    private final TaskPlanner planner = new TaskPlanner(null, true);
    private final ExecutionRouter router = new ExecutionRouter(true);
    private final FileInfo a = new FileInfo(UUID.randomUUID(), "装箱单.md", "upload", null, false);
    private final FileInfo b = new FileInfo(UUID.randomUUID(), "发票.txt", "upload", null, false);

    private Step status(FileInfo file, String parse, String index) {
        return new Step(1, STATUS.id, "ok", 1, "", List.of(new Status(file, 2, 1, parse, index, 0, 1)), false);
    }

    private Step history(FileInfo file, String parse) {
        var revision = new Revision(file.documentId(), file.name(), UUID.randomUUID(), 2, null, parse);
        return new Step(3, VERSIONS.id, "ok", 1, "", List.of(revision), false);
    }

    private TaskPlan direct(String text) {
        var plan = planner.plan(text);
        assertEquals(DIRECT, router.route(text, plan), text);
        assertEquals(CLARIFY, new ExecutionRouter(false).route(text, plan));
        assertTrue(plan.conditional());
        assertFalse(plan.steps().stream().map(s -> s.progress().toString()).anyMatch(s -> s.contains("装箱单")));
        return plan;
    }

    @Test
    void decisiveEvidenceDoesNotTurnUnknownIntoFalse() {
        var all = direct("先核对《装箱单.md》，若解析正常并且索引成功则查修订记录。");
        var any = direct("假如《装箱单.md》解析失败或索引出错，就查版本历史。");
        var allTable = List.of(MATCH, SKIP, UNKNOWN, SKIP, SKIP, SKIP, UNKNOWN, SKIP, UNKNOWN);
        var anyTable = List.of(SKIP, MATCH, UNKNOWN, MATCH, MATCH, MATCH, UNKNOWN, MATCH, UNKNOWN);
        int n = 0;
        for (var p : List.of("ready", "failed", "pending")) {
            for (var i : List.of("ready", "failed", "pending")) {
                var facts = List.of(status(a, p, i));
                assertEquals(allTable.get(n), new TaskVerifier(all, facts, null).decision(all.action(VERSIONS)));
                assertEquals(anyTable.get(n++), new TaskVerifier(any, facts, null).decision(any.action(VERSIONS)));
            }
        }
        assertEquals(List.of(1), all.steps().getLast().requires());
        assertEquals("ALL", all.steps().getLast().progress().get("condition"));
        assertEquals(2, any.action(VERSIONS).condition().terms().size());
        assertEquals(all, direct("《装箱单.md》解析和索引都正常的话再看版本记录。"));
        assertEquals(any, direct("如果《装箱单.md》的解析或索引失败，请列出版本历史。"));
    }

    @Test
    void observesBothTargetsBeforeTestingEvenWhenFirstConditionDecides() {
        var plan = direct("如果《装箱单.md》解析成功或《发票.txt》索引就绪，查两份的历史版本。");
        var ok = status(a, "ready", "ready");
        assertEquals(List.of(1, 2), plan.steps().get(2).requires());
        assertEquals(List.of(1, 2), plan.steps().get(3).requires());
        assertEquals(UNKNOWN, new TaskVerifier(plan, List.of(ok), null).decision(plan.action(VERSIONS)));
        assertEquals(UNKNOWN, new TaskVerifier(plan, List.of(ok, ok), null).decision(plan.action(VERSIONS)));
        var second = status(b, "failed", "pending");
        assertEquals(MATCH, new TaskVerifier(plan, List.of(ok, second), null).decision(plan.action(VERSIONS)));
        assertNull(new TaskVerifier(plan, List.of(ok, second, history(a, "ready"), history(b, "failed")), null).review());
        assertEquals("partial", new TaskVerifier(plan,
                List.of(ok, second, history(b, "failed"), history(a, "ready")), null).review().status());
    }

    @Test
    void independentSkipsDoNotShiftDocumentBindings() {
        var plan = direct("查《装箱单.md》和《发票.txt》，只对解析异常的文件查看历史版本。");
        assertEquals(List.of(1), plan.steps().get(2).requires());
        assertEquals(List.of(2), plan.steps().get(3).requires());
        var ok = status(a, "ready", "ready");
        var bad = status(b, "failed", "pending");
        var check = new TaskVerifier(plan, List.of(ok, bad, history(b, "failed")), null);
        assertTrue(check.missing().isEmpty());
        assertEquals("completed", check.review().status());
        assertTrue(check.review().message().contains("跳过《装箱单.md》"));
        assertEquals("partial", new TaskVerifier(plan, List.of(ok, bad, history(a, "ready")), null).review().status());
        assertEquals("partial", new TaskVerifier(plan, List.of(ok, bad, history(b, "ready")), null).review().status());
    }

    @Test
    void explicitHandoffIsDifferentFromAComparison() {
        var plan = direct("如果《装箱单.md》解析失败，再看《发票.txt》的版本历史。");
        assertEquals(List.of(STATUS, VERSIONS), plan.tools());
        assertEquals(List.of(1, 2), plan.steps().stream().map(TaskPlan.PlanStep::targetIndex).toList());
        var failed = status(a, "failed", "pending");
        assertNull(new TaskVerifier(plan, List.of(failed, history(b, "ready")), null).review());
        assertEquals("partial", new TaskVerifier(plan, List.of(failed, history(a, "failed")), null).review().status());
        var joint = direct("核对《装箱单.md》与《发票.txt》，若前者解析成功且后者索引失败，就列前者的历史版本。");
        assertEquals(a.name(), joint.action(VERSIONS).argument());
        assertEquals(List.of(1, 2), joint.steps().getLast().requires());
    }

    @Test
    void distinguishesRequirementsFromQuestionsAboutStatus() {
        for (String task : List.of("找到《装箱单》，我只要下架状态和版本历史。",
                "核对《装箱单.md》版本历史及索引是否正常，再查包装标准原文。")) {
            var plan = planner.plan(task);
            assertEquals(DIRECT, router.route(task, plan), task);
            assertFalse(plan.conditional());
        }
        assertEquals(HistoryGuard.Operator.ALL,
                direct("若《装箱单.md》和《发票.txt》两者解析成功，再列各自的历史版本。")
                        .action(VERSIONS).condition().operator());
        assertEquals(HistoryGuard.Operator.ANY,
                direct("《装箱单.md》解析错误或索引失败就列历史版本。").action(VERSIONS).condition().operator());
    }

    @Test
    void conditionalPhrasingCannotBecomeAnUnconditionalRead() {
        for (var text : List.of("《装箱单.md》是否已成功完成解析与索引？如条件满足，返回历史记录。",
                "请核对《装箱单.md》是否已通过解析，并且索引正常。如条件满足，请检索版本记录。",
                "查看《装箱单.md》与《发票.txt》，两者均通过解析判断后，按条件成立顺序列出各自的历史版本。",
                "如果《发票.txt》尚未处理完，再查历史明细。")) {
            var plan = planner.plan(text);
            assertTrue(plan.conditional() || router.route(text, plan) == CLARIFY, text);
        }
        assertEquals(HistoryGuard.Operator.ALL, direct("《装箱单.md》是否已成功解析与索引？如条件满足，查询版本历史。")
                .action(VERSIONS).condition().operator());
        assertEquals(HistoryGuard.single(1, PARSE_FAILED), direct("《装箱单.md》未解析成功时，列出《发票.txt》的版本记录。")
                .action(VERSIONS).condition());
        assertEquals(HistoryGuard.Operator.ANY, direct("若《装箱单.md》解析有误或索引异常，检索其版本记录。")
                .action(VERSIONS).condition().operator());
    }

    @Test
    void unsupportedBranchesNeverReachTheModelOrDispatcher() {
        for (var text : List.of("若《装箱单.md》解析失败且《发票.txt》解析成功，就查它的修订记录。",
                "若《装箱单.md》解析成功且索引就绪或解析失败，查历史版本。",
                "查《装箱单.md》与《发票.txt》，若两份都解析失败，查《新单.md》的版本历史。",
                "如果《装箱单.md》解析失败，查《发票》的版本历史。",
                "若《装箱单.md》解析成功，否则查《发票.txt》的版本历史。",
                "若《装箱单.md》解析成功且大小超过限制，查版本历史。",
                "若《装箱单.md》解析失败，查《发票.txt》的版本历史和索引。")) {
            assertEquals(CLARIFY, router.route(text, planner.plan(text)), text);
        }
        var guard = HistoryGuard.single(2, INDEX_READY);
        assertFalse(router.valid(new TaskPlan("rules", List.of(new Action(STATUS, a.name()),
                new Action(VERSIONS, b.name(), STATUS, guard)))));
    }
}
