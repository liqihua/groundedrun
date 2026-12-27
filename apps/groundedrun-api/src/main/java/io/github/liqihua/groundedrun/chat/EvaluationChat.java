package io.github.liqihua.groundedrun.chat;

import io.github.liqihua.groundedrun.access.LibraryScope;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

@Service
public class EvaluationChat {
    private final ChatService chat;

    EvaluationChat(ChatService chat) {
        this.chat = chat;
    }

    public record Outcome(UUID runId, String status, String answer, List<List<String>> rankings,
                          List<String> citations, boolean fallback, Double durationMs) {}

    public Outcome run(LibraryScope scope, String question, List<String> context, boolean rerank, boolean rewrite,
                       UUID experienceJob) {
        var detail = chat.evaluate(scope, question, context, rerank, rewrite, experienceJob);
        var run = detail.run();
        return new Outcome(run.runId(), run.status(), run.answer(),
                detail.searches().stream().map(step -> step.hits().stream().limit(5)
                        .map(hit -> hit.source().chunkId()).toList()).toList(),
                run.citations().stream().map(hit -> hit.source().chunkId()).distinct().toList(),
                detail.spans().stream().anyMatch(s -> s.status().equals("fallback")), detail.metrics().durationMs());
    }
}
