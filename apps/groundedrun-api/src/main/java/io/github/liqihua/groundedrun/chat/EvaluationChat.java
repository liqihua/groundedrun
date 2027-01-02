package io.github.liqihua.groundedrun.chat;

import io.github.liqihua.groundedrun.models.WorkspaceModels;
import io.github.liqihua.groundedrun.access.LibraryScope;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class EvaluationChat {
    private final ChatService chat;

    EvaluationChat(ChatService chat) {
        this.chat = chat;
    }

    public record Signals(Set<String> reviewed, Set<String> accepted, Set<String> rewrittenHits,
                          Set<String> originalHits, String failedStage, String fallbackStage,
                          boolean citationRejected) {}

    public record Outcome(UUID runId, String status, String answer, List<List<String>> rankings,
                          List<String> citations, boolean fallback, Double durationMs, Signals signals, List<List<String>> candidates) {}

    public Outcome run(LibraryScope scope, String question, List<String> context, boolean rerank, boolean rewrite,
                       UUID experienceJob, WorkspaceModels.Policy policy) {
        var evaluated = chat.evaluate(scope, question, context, rerank, rewrite, experienceJob, policy);
        var detail = evaluated.detail();
        var trace = evaluated.trace();
        var steps = detail.searches();
        var accepted = steps.stream().flatMap(s -> s.hits().stream()).filter(hit -> hit.number() > 0)
                .map(hit -> hit.source().chunkId()).collect(Collectors.toSet());
        var plan = detail.rewrite();
        int original = plan != null && plan.status().equals("applied") ? plan.queries().size() : 0;
        var signals = new Signals(trace.reviewed(), accepted,
                steps.stream().filter(s -> s.step() < original).flatMap(s -> s.hits().stream().limit(5))
                        .map(hit -> hit.source().chunkId()).collect(Collectors.toSet()),
                steps.stream().filter(s -> s.step() == original).flatMap(s -> s.hits().stream().limit(5))
                        .map(hit -> hit.source().chunkId()).collect(Collectors.toSet()),
                stage(detail, "failed"), stage(detail, "fallback"),
                detail.spans().stream().anyMatch(s -> s.stage().equals("citation") && s.status().equals("rejected")));
        var run = detail.run();
        return new Outcome(run.runId(), run.status(), run.answer(),
                detail.searches().stream().map(step -> step.hits().stream().limit(5)
                        .map(hit -> hit.source().chunkId()).toList()).toList(),
                run.citations().stream().map(hit -> hit.source().chunkId()).distinct().toList(),
                detail.spans().stream().anyMatch(s -> s.status().equals("fallback")), detail.metrics().durationMs(), signals,
                steps.stream().map(step -> step.trace() == null || step.trace().recall() == null
                        ? step.hits().stream().map(hit -> hit.source().chunkId()).toList()
                        : step.trace().recall().candidates().stream().map(c -> c.chunkId()).toList()).toList());
    }

    private static String stage(ChatRuns.Detail detail, String status) {
        return detail.spans().stream().filter(span -> span.status().equals(status))
                .map(RunTrace.Span::stage).findFirst().orElse(null);
    }
}
