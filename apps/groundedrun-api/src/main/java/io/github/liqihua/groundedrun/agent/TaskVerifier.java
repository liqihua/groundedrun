package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.agent.KnowledgeTools.FileInfo;
import io.github.liqihua.groundedrun.agent.KnowledgeTools.Hit;
import io.github.liqihua.groundedrun.agent.KnowledgeTools.Revision;
import io.github.liqihua.groundedrun.agent.KnowledgeTools.Status;
import io.github.liqihua.groundedrun.agent.ToolRuntime.Step;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.UUID;

import static io.github.liqihua.groundedrun.agent.AgentTool.*;

/** Check only observations of this run. Empty source/list results are valid negative answers. */
record TaskVerifier(TaskPlan plan, List<Step> steps, UUID choice) {
    record Finding(String status, String message) {}

    private Step success(AgentTool tool) {
        return success(tool, 0);
    }

    private Step success(AgentTool tool, int occurrence) {
        return steps.stream().filter(s -> s.tool().equals(tool.id) && "ok".equals(s.status()))
                .skip(occurrence).findFirst().orElse(null);
    }

    private List<FileInfo> candidates() {
        var lookup = success(DOCUMENTS);
        if (lookup == null) return List.of();
        return lookup.items().stream().map(FileInfo.class::cast).toList();
    }

    FileInfo target() {
        var files = candidates();
        if (files.isEmpty() || plan.action(DOCUMENTS) == null) return null;
        // A user selection must still match the current authorized lookup, even on a new run.
        if (choice != null) return files.stream().filter(f -> f.documentId().equals(choice)).findFirst().orElse(null);
        String requested = plan.action(DOCUMENTS).argument();
        if (files.size() == 1 && !TaskPlanner.fullFilename(requested)) return files.getFirst();
        var exact = files.stream().filter(f -> f.name().equalsIgnoreCase(requested)).toList();
        return exact.size() == 1 ? exact.getFirst() : null;
    }

    Finding clarification() {
        if ("clarify".equals(plan.mode())) {
            if (plan.actions().isEmpty()) return ask("请明确要检查的目标和允许执行的操作。");
            return ask(plan.action(SYNC) == null ? "请补充要检查的文档全名，例如《使用指南.md》。"
                    : "请写明知识源全名，或明确指定所有知识源。");
        }
        if (plan.actions().stream().anyMatch(a -> a.dependsOn() == DOCUMENTS) && success(DOCUMENTS) != null
                && target() == null) {
            if (candidates().isEmpty()) return ask("没有找到目标文档，请核对文件名后重新提交。");
            if (choice == null && candidates().size() == 1)
                return ask("没有完全匹配的文件名，请确认是否要检查候选文档。");
            return ask(choice == null ? "匹配到多份文档，请选择要检查的文件。"
                    : "所选文档已不在当前结果中，请重新选择或修改文件名。");
        }
        for (var step : steps) {
            if ("ambiguous".equals(step.status())) {
                return ask(step.tool().equals(SYNC.id) ? "有多个匹配的知识源，请指定完整名称或知识源 ID。"
                        : "找到多个匹配项，请用完整文件名或文档 ID 指定目标。");
            }
            if ("missing".equals(step.status()) && (step.tool().equals(STATUS.id) || step.tool().equals(VERSIONS.id))
                    && plan.action(DOCUMENTS) == null) {
                return ask("没有找到目标文档，请核对文件名后重新提交。");
            }
        }
        return null;
    }

    private static Finding ask(String message) {
        return new Finding("clarification", message);
    }

    private static Finding incomplete(String message) {
        return new Finding("partial", message);
    }

    Status observedStatus() {
        var step = success(STATUS);
        if (step == null || step.items().size() != 1 || !(step.items().getFirst() instanceof Status status)) return null;
        if (plan.action(STATUS).dependsOn() == DOCUMENTS
                && (target() == null || !target().documentId().equals(status.file().documentId()))) return null;
        return status;
    }

    HistoryCondition.Decision decision(TaskPlan.Action action) {
        return action.condition().evaluate(observedStatus());
    }

    List<TaskPlan.Action> missing() {
        var remaining = new ArrayList<TaskPlan.Action>();
        var counts = new EnumMap<AgentTool, Integer>(AgentTool.class);
        for (var action : plan.actions()) {
            int occurrence = counts.merge(action.tool(), 1, Integer::sum) - 1;
            if (action.condition() != null && decision(action) == HistoryCondition.Decision.SKIP) continue;
            if (success(action.tool(), occurrence) == null) remaining.add(action);
        }
        return remaining;
    }

    Finding review() {
        if (plan.actions().isEmpty() && !"clarify".equals(plan.mode())) return null;
        var question = clarification();
        if (question != null) return question;
        if (plan.conditional()) {
            var history = plan.action(VERSIONS);
            var decision = decision(history);
            if (decision == HistoryCondition.Decision.UNKNOWN)
                return incomplete("还没有确定的文档状态，已暂停查询历史版本。");
            if (decision == HistoryCondition.Decision.SKIP) {
                if (success(VERSIONS) != null) return incomplete("条件不成立，但执行了历史查询，请核对执行记录。");
                return new Finding("completed", "未满足“" + history.condition().label + "”条件，已跳过历史版本查询。");
            }
        }
        if (!missing().isEmpty()) return incomplete("计划仍有步骤未完成，请查看执行过程并重试。");

        var first = reviewTarget(0);
        if (first != null || !plan.comparison()) return first;
        return reviewTarget(1);
    }

    private Finding reviewTarget(int index) {
        var metadata = success(STATUS, index);
        var history = success(VERSIONS, index);
        var search = success(SEARCH);
        if (history != null && history.items().isEmpty()) return incomplete("未取得版本历史。");
        if (metadata != null) {
            if (metadata.items().size() != 1) return incomplete("没有取得唯一的文档状态。");
            var state = (Status) metadata.items().getFirst();
            if (plan.comparison() && !state.file().name().equalsIgnoreCase(plan.action(STATUS, index).argument()))
                return incomplete("比较结果与目标文件不符，请核对两份文件名。");
            if (plan.action(STATUS).dependsOn() != null && !state.file().documentId().equals(target().documentId()))
                return incomplete("文档状态与选中的文件不符，请重新核对。");
            if (history != null) {
                var latest = (Revision) history.items().getFirst();
                if (!latest.documentId().equals(state.file().documentId())
                        || latest.number() != state.latestVersion() || !latest.parseState().equals(state.parseState()))
                    return incomplete("版本记录和文档状态不一致，可能刚发生更新，请重试。");
            }
            if (search != null) {
                if (search.items().isEmpty()) return incomplete("没有检索结果，无法验证目标文档的实际命中版本。");
                var first = (Hit) search.items().getFirst();
                if (!first.documentId().equals(state.file().documentId()))
                    return incomplete("首条结果来自其他文档，无法确认目标文档为首条命中，请补充更具体的检索词。");
                if (state.searchableVersion() == null || first.version() != state.searchableVersion()
                        || first.chunkId() == null || first.chunkId().isBlank())
                    return incomplete("首条命中与当前可检索版本不一致，请重新检查索引和检索结果。");
            }
        }
        return null;
    }
}
