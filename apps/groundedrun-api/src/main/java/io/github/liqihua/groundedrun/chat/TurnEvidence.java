package io.github.liqihua.groundedrun.chat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import io.github.liqihua.groundedrun.retrieval.SearchResult;

import static io.github.liqihua.groundedrun.chat.ChatRuns.Evidence;
import static io.github.liqihua.groundedrun.chat.ChatRuns.Source;

/** Citation numbers belong to one run, including its optional second retrieval. */
final class TurnEvidence {
    static final String INSUFFICIENT = "当前资料不足，无法根据已上传的文档回答这个问题。";
    private static final Pattern REFERENCE = Pattern.compile("\\[([0-9]+)]");
    private final UUID runId;
    private final ChatRuns store;
    private final Function<String, SearchResult> retriever;
    private final LinkedHashMap<String, Evidence> supplied = new LinkedHashMap<>();
    private final Consumer<String> searchStarted;
    private final Function<List<Evidence>, Map<String, List<String>>> review;
    private int steps;
    private boolean emptyLibrary;

    TurnEvidence(UUID runId, ChatRuns store, Function<String, SearchResult> retriever, Consumer<String> searchStarted,
                 Function<List<Evidence>, Map<String, List<String>>> review) {
        this.runId = runId;
        this.store = store;
        this.retriever = retriever;
        this.searchStarted = searchStarted;
        this.review = review;
    }

    synchronized String search(String query) {
        if (steps >= 2 || query == null || query.isBlank() || query.length() > 1024) return "没有更多证据。";
        store.beginSearch(runId, ++steps, query);
        searchStarted.accept(query);
        var result = retriever.apply(query);
        emptyLibrary = result.matches().isEmpty();
        var hits = result.matches().stream().map(TurnEvidence::hit).toList();
        store.endSearch(runId, steps, hits, result.trace());
        // Only raw cosine similarity has a 0.40 threshold. Lexical hits still require review.
        var candidates = hits.stream().limit(3)
            .filter(hit -> hit.ranking().bm25Rank() != null ||
                (hit.ranking().vectorScore() != null && hit.ranking().vectorScore() >= 0.40))
            .toList();
        var quotes = review.apply(candidates);
        if (quotes.isEmpty()) return "没有找到直接回答当前问题的资料。";

        var audited = new ArrayList<>(hits);
        var context = new StringBuilder();
        for (var candidate : candidates) {
            String excerpt = quotes.getOrDefault(candidate.source().chunkId(), List.of()).stream()
                    .filter(candidate.text()::contains)
                    .collect(Collectors.joining("\n"));
            if (excerpt.isEmpty()) continue;
            String key = candidate.source().chunkId();
            var previous = supplied.get(key);
            int number = previous == null ? supplied.size() + 1 : previous.number();
            var hit = new Evidence(number, candidate.source(), candidate.score(), candidate.text(), excerpt, candidate.ranking());
            if (previous != null && !previous.excerpt().contains(excerpt)) {
                supplied.put(key, new Evidence(number, hit.source(), hit.score(), hit.text(), previous.excerpt() + "\n" + excerpt, hit.ranking()));
            } else {
                supplied.putIfAbsent(key, hit);
            }
            audited.set(hits.indexOf(candidate), hit);
            context.append("[").append(number).append("] 原文：").append(excerpt)
                .append("\n来源文件：").append(hit.source().documentName()).append("，章节：").append(hit.source().heading())
                .append("\n\n");
        }
        store.endSearch(runId, steps, audited, result.trace());
        return context.isEmpty() ? "没有找到直接回答当前问题的资料。" : context.toString();
    }

    private static Evidence hit(SearchResult.Match match) {
        var doc = match.document();
        var m = doc.getMetadata();
        var source = new Source((String) m.get("documentId"), (String) m.get("documentName"), (String) m.get("versionId"),
            (int) m.get("versionNumber"), doc.getId(), (int) m.get("ordinal"), (String) m.get("heading"),
            (Map<?, ?>) m.get("location"));
        return new Evidence(0, source, doc.getScore(), doc.getText(), null, match.ranking());
    }

    synchronized boolean hasEvidence() {
        return !supplied.isEmpty();
    }

    boolean emptyLibrary() {
        return emptyLibrary;
    }

    List<Evidence> citations(String answer) {
        if (answer.isBlank() || answer.contains("资料不足")) return List.of();
        var used = new LinkedHashMap<Integer, Evidence>();
        for (String paragraph : answer.split("\\R+")) {
            if (paragraph.isBlank()) continue;
            var matcher = REFERENCE.matcher(paragraph);
            if (!matcher.find()) return List.of();
            do {
                String number = matcher.group(1);
                var match = supplied.values().stream().filter(e -> Integer.toString(e.number()).equals(number)).findFirst();
                if (match.isEmpty()) return List.of();
                used.putIfAbsent(match.get().number(), match.get());
            } while (matcher.find());
        }
        return List.copyOf(used.values());
    }
}
