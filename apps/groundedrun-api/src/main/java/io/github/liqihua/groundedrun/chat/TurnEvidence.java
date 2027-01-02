package io.github.liqihua.groundedrun.chat;

import io.github.liqihua.groundedrun.access.LibraryScope;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import io.github.liqihua.groundedrun.retrieval.BusinessCodes;
import io.github.liqihua.groundedrun.retrieval.SearchResult;
import io.github.liqihua.groundedrun.retrieval.LocalEmbeddings;

import static io.github.liqihua.groundedrun.chat.ChatRuns.Evidence;
import static io.github.liqihua.groundedrun.chat.ChatRuns.Source;

/** Citation numbers belong to one run, including its optional second retrieval. */
final class TurnEvidence {
    static final String INSUFFICIENT = "当前资料不足，无法根据已上传的文档回答这个问题。";
    private static final Pattern REFERENCE = Pattern.compile("\\[([0-9]+)]");
    private static final Pattern CITATION_GROUP = Pattern.compile("(?:\\[[0-9]+]\\s*)+");
    private final RunTrace trace;
    private final UUID runId;
    private final LibraryScope scope;
    private final ChatRuns store;
    private final BiFunction<String, String, SearchResult> retriever;
    private final LinkedHashMap<String, Evidence> supplied = new LinkedHashMap<>();
    private final Consumer<String> searchStarted;
    private final Function<List<Evidence>, Map<String, List<String>>> review;
    private final Set<String> searched = new HashSet<>();
    private boolean checkClaims;
    private boolean guide;
    private FollowUp focus;
    private Set<String> protectedCodes = Set.of();
    private int steps;
    private SearchResult.Trace firstSearch;
    private boolean toolUsed;
    private boolean emptyLibrary = true;

    private record Attempt(int number, List<Evidence> hits, SearchResult.Trace trace) {}

    TurnEvidence(LibraryScope scope, UUID runId, ChatRuns store, RunTrace trace, BiFunction<String, String, SearchResult> retriever, Consumer<String> searchStarted,
                 Function<List<Evidence>, Map<String, List<String>>> review) {
        this.trace = trace;
        this.runId = runId;
        this.scope = scope;
        this.store = store;
        this.retriever = retriever;
        this.searchStarted = searchStarted;
        this.review = review;
    }

    interface SectionSearch {
        SearchResult lookup(SearchResult.Trace first, List<String> anchors, String reason, boolean siblings);
    }

    String initial(List<String> queries, boolean verify, FollowUp focus, boolean guide,
                   GuidePlan requirements, SectionSearch sections) {
        this.guide = guide;
        this.focus = focus;
        checkClaims = verify;
        if (verify) protectedCodes = BusinessCodes.codes(focus == null ? queries.getLast() : focus.resolved());
        return collect(queries, requirements, sections);
    }

    synchronized String search(String query) {
        return trace.measure("searchKnowledge", stage -> {
            stage.argument = query == null ? null : query.substring(0, Math.min(1024, query.length())).replace((char) 0, ' ');
            int before = steps;
            String response = supplement(query);
            if (steps == before) {
                stage.status = "rejected";
                stage.summary = response;
            } else {
                stage.step = steps;
                if (response.startsWith("[")) {
                    String ids = response.lines().filter(line -> line.matches("^\\[\\d+\\] 原文：.*"))
                            .map(line -> line.substring(0, line.indexOf(']') + 1)).collect(Collectors.joining(" "));
                    stage.summary = "返回原句 " + ids + "，见检索 " + steps;
                } else {
                    stage.summary = response;
                }
            }
            return response;
        });
    }

    private String supplement(String query) {
        if (toolUsed || query == null || query.isBlank() || query.indexOf(0) >= 0 || query.length() > 1024 || searched.contains(query.strip()))
            return "没有更多证据。";
        toolUsed = true;
        if (checkClaims && !BusinessCodes.codes(query).equals(protectedCodes))
            return "补充检索必须保留原问题的编号。";
        return collect(List.of(query.strip()), null, null);
    }

    private String collect(List<String> queries, GuidePlan requirements, SectionSearch sections) {
        var attempts = new ArrayList<Attempt>();
        for (String query : queries) {
            if (!searched.add(query)) continue;
            store.beginSearch(scope, runId, ++steps, query);
            searchStarted.accept(query);
            var result = trace.measure("retrieval", stage -> {
                stage.step = steps;
                var found = retriever.apply(query, stage.key);
                stage.summary = "检索 " + steps + " · " + found.matches().size() + " 条命中";
                if (found.trace().embeddingMs() != null) stage.summary += " · " + LocalEmbeddings.REVISION;
                var rerank = found.trace().rerank();
                if (rerank != null && !"applied".equals(rerank.status()) && !"empty".equals(rerank.status())) {
                    stage.status = "fallback";
                    stage.summary += " · 重排回退 " + rerank.status();
                }
                return found;
            });
            var hits = result.matches().stream().map(TurnEvidence::hit).toList();
            if (!hits.isEmpty()) emptyLibrary = false;
            store.endSearch(scope, runId, steps, hits, result.trace());
            if (steps == 1) firstSearch = result.trace();
            attempts.add(new Attempt(steps, hits, result.trace()));
        }

        // Interleave ranks to give each intent a chance. Scores from different queries
        // are not comparable. Review a passage only once, regardless of how it was found.
        var selected = new LinkedHashMap<String, Evidence>();
        // When the user narrowed the scope, allow lower-ranked matches into the bounded
        // review window instead of filling it with other cities or product numbers.
        var selection = guide && requirements == null && attempts.size() == 1
                ? attempts.getFirst().trace().recall().selection() : null;
        int depth = selection != null ? selection.window() : focus == null && !guide ? 3 : 5;
        for (int rank = 0; rank < depth; rank++) {
            for (var attempt : attempts) {
                if (rank >= attempt.hits().size()) continue;
                var hit = attempt.hits().get(rank);
                if (selection != null && !selection.reviewRanks().contains(rank + 1)) continue;
                if (focus != null && !focus.relevant(hit)) continue;
                if (hit.ranking().bm25Rank() != null ||
                        (hit.ranking().vectorScore() != null && hit.ranking().vectorScore() >= 0.40)) {
                    selected.putIfAbsent(hit.source().chunkId(), hit);
                }
            }
        }
        // A guide has exactly one initial search. Look up missing evidence once, before
        // verification. Keep the original five ranks intact and audit neighbours separately.
        if (requirements != null && attempts.size() == 1) {
            var first = attempts.getFirst();
            var anchors = requirements.anchors(List.copyOf(selected.values()));
            if (!anchors.isEmpty()) {
                String reason = "章节补查 · " + requirements.requirement();
                store.beginSearch(scope, runId, ++steps, reason);
                searchStarted.accept(reason);
                var extra = trace.measure("retrieval", stage -> {
                    stage.step = steps;
                    var result = sections.lookup(first.trace(), anchors, reason, requirements.siblings());
                    stage.summary = reason + " · " + result.matches().size() + " 条同版本相邻片段";
                    return result;
                });
                var hits = extra.matches().stream().map(TurnEvidence::hit).toList();
                store.endSearch(scope, runId, steps, hits, extra.trace());
                attempts.add(new Attempt(steps, hits, extra.trace()));
                hits.forEach(hit -> selected.putIfAbsent(hit.source().chunkId(), hit));
            }
        }
        int limit = requirements != null ? 10 : selection != null ? depth : Math.max(guide ? 5 : 3, attempts.size());
        var candidates = selected.values().stream().limit(limit).toList();
        return record(attempts, candidates, review.apply(candidates), selection, depth, selected.keySet());
    }

    void recover(String reason, Function<SearchResult.Trace, SearchResult> lookup,
                 Function<List<Evidence>, Map<String, List<String>>> verify) {
        if (!guide || steps != 1 || hasEvidence() || emptyLibrary || toolUsed) return;
        toolUsed = true;
        store.beginSearch(scope, runId, ++steps, reason);
        searchStarted.accept(reason);
        var result = trace.measure("retrieval", stage -> {
            stage.step = steps;
            var found = lookup.apply(firstSearch);
            stage.summary = reason + " · " + found.trace().recall().uniqueCount() + " 段中选出 " + found.matches().size() + " 段";
            return found;
        });
        var hits = result.matches().stream().map(TurnEvidence::hit).toList();
        store.endSearch(scope, runId, steps, hits, result.trace());
        if (!hits.isEmpty()) {
            record(List.of(new Attempt(steps, hits, result.trace())), hits, verify.apply(hits), null, hits.size(), Set.of());
        }
    }

    private String record(List<Attempt> attempts, List<Evidence> candidates, Map<String, List<String>> quotes,
                          SearchResult.Selection selection, int depth, Set<String> selected) {
        var reviewed = candidates.stream().map(h -> h.source().chunkId()).collect(Collectors.toSet());

        var audited = new LinkedHashMap<String, Evidence>();
        var context = new StringBuilder();
        // Preserve the order of the verified instructions even when a later step ranked higher.
        var ordered = guide ? quotedOrder(candidates, quotes) : candidates;
        for (var candidate : ordered) {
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
            audited.put(key, hit);
            context.append("[").append(number).append("] 原文：").append(excerpt)
                .append("\n来源文件：").append(hit.source().documentName()).append("，章节：").append(hit.source().heading())
                .append("\n\n");
        }
        for (var attempt : attempts) {
            var updated = new ArrayList<>(attempt.hits());
            var reasons = new LinkedHashMap<String, String>();
            for (int i = 0; i < updated.size(); i++) {
                var old = updated.get(i);
                var used = audited.get(old.source().chunkId());
                String chunk = old.source().chunkId();
                if (used == null) {
                    String reason = reviewed.contains(chunk) ? "review_rejected"
                            : selection != null && !selection.reviewRanks().contains(i + 1) ? "section_cut"
                            : i >= depth || selected.contains(chunk) ? "review_limit"
                            : focus != null && !focus.relevant(old) ? "context_mismatch" : "weak_signal";
                    reasons.put(chunk, reason);
                    continue;
                }
                reasons.put(chunk, "accepted");
                // Keep the rank specific to this step even when another query found it first.
                updated.set(i, new Evidence(used.number(), old.source(), old.score(), old.text(), used.excerpt(), old.ranking()));
            }
            if (!updated.isEmpty()) store.endSearch(scope, runId, attempt.number(), updated, attempt.trace().decisions(reasons));
        }
        return context.isEmpty() ? "没有找到直接回答当前问题的资料。" : context.toString();
    }

    private static List<Evidence> quotedOrder(List<Evidence> candidates, Map<String, List<String>> quotes) {
        var byId = candidates.stream().collect(Collectors.toMap(e -> e.source().chunkId(), Function.identity()));
        return quotes.keySet().stream().filter(byId::containsKey).map(byId::get).toList();
    }

    static Evidence hit(SearchResult.Match match) {
        var doc = match.document();
        var m = doc.getMetadata();
        var source = new Source((String) m.get("documentId"), (String) m.get("documentName"), (String) m.get("versionId"),
            (int) m.get("versionNumber"), doc.getId(), (int) m.get("ordinal"), (String) m.get("heading"),
            (Map<?, ?>) m.get("location"));
        return new Evidence(0, source, doc.getScore() == null ? 0 : doc.getScore(), doc.getText(), null, match.ranking());
    }

    String excerpts() {
        return supplied.values().stream().flatMap(e -> e.excerpt().lines()
                .map(line -> line + " [" + e.number() + "]")).collect(Collectors.joining("\n"));
    }

    synchronized boolean hasEvidence() {
        return !supplied.isEmpty();
    }

    boolean recovered() {
        return guide && toolUsed && hasEvidence();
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
            if (checkClaims && !supportedValues(paragraph, used)) return List.of();
        }
        if (!protectedCodes.isEmpty()) {
            var cited = used.values().stream().map(TurnEvidence::proof).collect(Collectors.joining("\n"));
            if (!BusinessCodes.codes(cited).containsAll(protectedCodes)) return List.of();
        }
        return List.copyOf(used.values());
    }

    private static String proof(Evidence item) {
        return item.source().heading() + "\n" + item.excerpt();
    }

    // Check each claim against its own following citation(s), even within a single paragraph.
    private boolean supportedValues(String paragraph, Map<Integer, Evidence> used) {
        var markers = CITATION_GROUP.matcher(paragraph);
        int start = 0;
        while (markers.find()) {
            String claim = paragraph.substring(start, markers.start());
            var references = REFERENCE.matcher(markers.group()).results()
                    .map(m -> used.get(Integer.parseInt(m.group(1)))).toList();
            String quotes = references.stream().map(Evidence::excerpt).collect(Collectors.joining("\n"));
            String sources = references.stream().map(TurnEvidence::proof).collect(Collectors.joining("\n"));
            if (focus != null && !focus.binds(claim, references)) return false;
            if (!BusinessCodes.codes(sources).containsAll(BusinessCodes.codes(claim))
                    || !BusinessCodes.numbers(quotes).containsAll(BusinessCodes.numbers(claim))) return false;
            start = markers.end();
        }
        String tail = paragraph.substring(start);
        return BusinessCodes.numbers(tail).isEmpty() && BusinessCodes.codes(tail).isEmpty();
    }
}
