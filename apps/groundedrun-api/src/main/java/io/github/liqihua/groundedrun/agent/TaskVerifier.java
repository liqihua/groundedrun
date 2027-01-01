package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.agent.KnowledgeTools.FileInfo;
import io.github.liqihua.groundedrun.agent.KnowledgeTools.Hit;
import io.github.liqihua.groundedrun.agent.KnowledgeTools.Revision;
import io.github.liqihua.groundedrun.agent.KnowledgeTools.Status;
import io.github.liqihua.groundedrun.agent.ToolRuntime.Step;

import io.github.liqihua.groundedrun.retrieval.SupportQuestion;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.UUID;

import static io.github.liqihua.groundedrun.agent.AgentTool.*;

/** Check only observations of this run. Empty source/list results are valid negative answers. */
record TaskVerifier(TaskPlan plan, List<Step> steps, UUID choice) {
    record Finding(String status, String message, String reason) {}

    private Step success(AgentTool tool) {
        return success(tool, 0);
    }

    private Step success(AgentTool tool, int occurrence) {
        return steps.stream().filter(s -> s.tool().equals(tool.id) && "ok".equals(s.status()))
                .skip(occurrence).findFirst().orElse(null);
    }

    List<FileInfo> candidates() {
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
            if (plan.actions().isEmpty()) return ask("UNRESOLVED_TASK", "请明确要检查的目标和允许执行的操作。涉及两份文档时，请写明是逐份判断、一起查询，还是只查其中一份。");
            return plan.action(SYNC) == null ? ask("DOCUMENT_REQUIRED", "请补充要检查的文档全名，例如《使用指南.md》。")
                    : ask("SOURCE_REQUIRED", "请写明知识源全名，或明确指定所有知识源。");
        }
        if (plan.actions().stream().anyMatch(a -> a.dependsOn() == DOCUMENTS) && success(DOCUMENTS) != null
                && target() == null) {
            if (candidates().isEmpty()) return ask("DOCUMENT_MISSING", "没有找到目标文档，请核对文件名后重新提交。");
            if (choice == null && candidates().size() == 1)
                return ask("DOCUMENT_CHOICE", "没有完全匹配的文件名，请确认是否要检查候选文档。");
            return choice == null ? ask("DOCUMENT_CHOICE", "匹配到多份文档，请选择要检查的文件。")
                    : ask("CANDIDATE_CHANGED", "所选文档已不在当前结果中，请重新选择或修改文件名。");
        }
        for (var step : steps) {
            if ("ambiguous".equals(step.status())) {
                return step.tool().equals(SYNC.id) ? ask("SOURCE_REQUIRED", "有多个匹配的知识源，请指定完整名称或知识源 ID。")
                        : ask("DOCUMENT_REQUIRED", "找到多个匹配项，请用完整文件名或文档 ID 指定目标。");
            }
            if ("missing".equals(step.status()) && (step.tool().equals(STATUS.id) || step.tool().equals(VERSIONS.id))
                    && plan.action(DOCUMENTS) == null) {
                return ask("DOCUMENT_MISSING", "没有找到目标文档，请核对文件名后重新提交。");
            }
        }
        return null;
    }

    private static Finding ask(String reason, String message) {
        return new Finding("clarification", message, reason);
    }

    private static Finding incomplete(String message) {
        return new Finding("partial", message, null);
    }

    private Status observedStatus(int ordinal) {
        var action = plan.action(STATUS, ordinal - 1);
        var step = success(STATUS, ordinal - 1);
        if (action == null || step == null || step.items().size() != 1
                || !(step.items().getFirst() instanceof Status status)) return null;
        if (action.dependsOn() == DOCUMENTS) {
            if (target() == null || !target().documentId().equals(status.file().documentId())) return null;
        } else if (!status.file().name().equalsIgnoreCase(action.argument())) return null;
        return status;
    }

    Status observedTarget(String name) {
        for (int n = 1; n <= 2; n++) {
            var action = plan.action(STATUS, n - 1);
            if (action != null && name.equals(action.argument())) return observedStatus(n);
        }
        return null;
    }

    HistoryCondition.Decision decision(TaskPlan.Action action) {
        // Even short-circuited expressions require actual observations for all referenced documents.
        if (action.condition().targets().stream().anyMatch(n -> observedStatus(n) == null))
            return HistoryCondition.Decision.UNKNOWN;
        return action.condition().evaluate(this::observedStatus);
    }

    List<TaskPlan.Action> missing() {
        var remaining = new ArrayList<TaskPlan.Action>();
        var counts = new EnumMap<AgentTool, Integer>(AgentTool.class);
        for (var action : plan.actions()) {
            if (action.condition() != null && decision(action) == HistoryCondition.Decision.SKIP) continue;
            int occurrence = counts.merge(action.tool(), 1, Integer::sum) - 1;
            if (success(action.tool(), occurrence) == null) remaining.add(action);
        }
        return remaining;
    }

    Finding review() {
        if (plan.actions().isEmpty() && !"clarify".equals(plan.mode())) {
            if (!steps.isEmpty() && steps.stream().allMatch(s -> s.items().isEmpty()))
                return incomplete("没有查到可核实的对象或片段，请补充文件名或业务关键词。");
            return null;
        }
        var question = clarification();
        if (question != null) return question;
        if (plan.support()) return reviewSupport();
        if (plan.actions().size() == 1 && plan.action(SEARCH) != null && success(SEARCH) != null
                && success(SEARCH).items().isEmpty())
            return incomplete("没有检索到正文依据，请核对关键词或文档的可检索版本。");
        if (plan.actions().size() == 1 && plan.action(DOCUMENTS) != null
                && plan.action(DOCUMENTS).argument() != null && !plan.action(DOCUMENTS).argument().isBlank()
                && success(DOCUMENTS) != null && candidates().isEmpty())
            return incomplete("没有找到指定的文件，请核对文件名。");
        if (plan.conditional()) return reviewGuards();
        if (!missing().isEmpty()) return incomplete("计划仍有步骤未完成，请查看执行过程并重试。");

        var first = reviewTarget(0);
        if (first != null || !plan.comparison()) return first;
        return reviewTarget(1);
    }

    // A diagnosis needs live observations. Finding related instructions only completes a lookup.
    private Finding reviewSupport() {
        var step = success(SEARCH);
        if (step == null || steps.size() != 1) return incomplete("未取得正文检索结果。");
        var question = SupportQuestion.detect(plan.action(SEARCH).argument());
        Hit best = null;
        int score = 0;
        for (var item : step.items()) {
            if (!(item instanceof Hit hit) || hit.documentId() == null || hit.version() < 1
                    || hit.versionId() == null || hit.versionId().isBlank() || hit.chunkId() == null || hit.chunkId().isBlank()
                    || question == null || hit.excerpt() == null || !question.related(hit.excerpt())) continue;
            int matches = question.relevance(hit.excerpt());
            if (matches > score) {
                best = hit;
                score = matches;
            }
        }
        String excerpt = best == null ? "未找到足够相关的正文，请补充具体功能或操作步骤。"
                : "相关原文《" + best.name() + "》V" + best.version() + "：" + best.excerpt();
        if ("symptom".equals(plan.mode()))
            return incomplete("仅凭现象无法确认故障原因，请补充版本、复现步骤和脱敏错误信息。\n" + excerpt);
        return best == null ? incomplete(excerpt) : new Finding("completed", excerpt, null);
    }

    private Finding reviewGuards() {
        var reasons = new ArrayList<String>();
        int histories = 0;
        for (var action : plan.actions()) {
            if (action.condition() == null) continue;
            String name = plan.multipleTargets() ? "《" + action.argument() + "》" : "";
            switch (decision(action)) {
                case UNKNOWN -> { return incomplete("还没有确定的文档状态，无法判断" + name + "的历史查询条件。"); }
                case SKIP -> reasons.add("未满足“" + action.condition().label(plan.multipleTargets())
                        + "”条件，已跳过" + name + "历史版本查询。");
                case MATCH -> {
                    var step = success(VERSIONS, histories++);
                    if (step == null || step.items().isEmpty()) return incomplete("未取得" + name + "版本历史。");
                    var target = observedTarget(action.argument());
                    var latest = (Revision) step.items().getFirst();
                    if (target == null ? !action.argument().equalsIgnoreCase(latest.documentName())
                            : !consistent(latest, target)) return incomplete("版本记录和目标文档状态不一致，请重新核对。");
                    if (step.items().stream().map(Revision.class::cast)
                            .anyMatch(r -> !r.documentId().equals(latest.documentId())))
                        return incomplete("历史版本来自不同文档，请重新核对。");
                }
            }
        }
        if (steps.stream().filter(s -> s.tool().equals(VERSIONS.id)).count() != histories)
            return incomplete("历史查询次数与分支条件不符，请核对执行记录。");
        return reasons.isEmpty() ? null : new Finding("completed", String.join("\n", reasons), null);
    }

    private boolean consistent(Revision latest, Status state) {
        return latest.documentId().equals(state.file().documentId())
                && latest.number() == state.latestVersion() && latest.parseState().equals(state.parseState());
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
                if (!consistent(latest, state))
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
