package io.github.liqihua.groundedrun.chat;

import io.github.liqihua.groundedrun.models.ModelRun;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.ChatModel;

import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;

/** One clock per turn. Agent callbacks can run on other threads and contain nested searches. */
final class RunTrace {
    private final ModelRun run;

    RunTrace(ModelRun run) { this.run = run; }

    String blocked() { return run.blocked(); }

    static final String PROMPT_VERSION = "qa-11.5-evidence-v1";
    record Span(int sequence, String stage, double startMs, double durationMs, String status, String summary,
                Integer step, String argument, Integer inputTokens, Integer outputTokens) {}

    private final long start = System.nanoTime();
    private final List<Span> spans = new ArrayList<>();
    private final Set<String> reviewed = new HashSet<>();
    private int sequence;

    // The evaluator must distinguish search hits from the subset actually sent for review.
    synchronized void reviewed(List<ChatRuns.Evidence> candidates) {
        candidates.forEach(hit -> reviewed.add(hit.source().chunkId()));
    }

    synchronized Set<String> reviewed() {
        return Set.copyOf(reviewed);
    }
    private Double firstTokenMs;

    private static double millis(long nanos) {
        return Math.round(nanos / 10_000.0) / 100.0;
    }

    double elapsed() {
        return millis(System.nanoTime() - start);
    }

    synchronized void firstToken() {
        if (firstTokenMs == null) firstTokenMs = elapsed();
    }

    synchronized Double firstTokenMs() {
        return firstTokenMs;
    }

    synchronized List<Span> snapshot() {
        return List.copyOf(spans);
    }

    static final class Stage {
        final ChatModel model;
        final String key;
        Stage(ChatModel model, String key) {
            this.model = model;
            this.key = key;
        }
        String status = "ok";
        String summary = "";
        Integer step;
        String argument;
        private Integer input;
        private Integer output;

        // Streaming response metadata is cumulative within a model call. Keep only the last report.
        synchronized void usage(ChatResponse response) {
            var usage = response.getMetadata().getUsage();
            if (usage == null) return;
            if (usage.getPromptTokens() != null && usage.getPromptTokens() > 0) input = usage.getPromptTokens();
            if (usage.getCompletionTokens() != null && usage.getCompletionTokens() > 0) output = usage.getCompletionTokens();
        }

        // ReactAgent emits one completion per model call, including the call requesting a tool.
        synchronized void addCall(Integer in, Integer out) {
            if (in != null && in > 0) input = input == null ? in : input + in;
            if (out != null && out > 0) output = output == null ? out : output + out;
        }
    }

    <T> T measure(String name, Function<Stage, T> action) {
        int index;
        synchronized (this) {
            index = ++sequence;
        }
        long since = System.nanoTime();
        String key = "rag:" + index;
        Stage stage = new Stage(run.model(name, key), key);
        try {
            return action.apply(stage);
        } catch (RuntimeException ex) {
            stage.status = "failed";
            // Provider messages may contain request bodies, credentials or source text.
            stage.summary = ex.getClass().getSimpleName();
            throw ex;
        } finally {
            synchronized (this) {
                spans.add(new Span(index, name, millis(since - start), millis(System.nanoTime() - since),
                        stage.status, stage.summary, stage.step, stage.argument, stage.input, stage.output));
            }
        }
    }
}
