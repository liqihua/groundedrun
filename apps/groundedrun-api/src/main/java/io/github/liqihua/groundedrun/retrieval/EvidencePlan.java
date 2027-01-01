package io.github.liqihua.groundedrun.retrieval;

import io.github.liqihua.groundedrun.retrieval.SearchResult.Match;
import io.github.liqihua.groundedrun.retrieval.SearchResult.Ranking;
import io.github.liqihua.groundedrun.retrieval.SearchResult.Selection;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Per-question budgets and coverage over authorized passages. No model-generated text is evidence. */
public final class EvidencePlan {
    private static final Pattern NON_BODY = Pattern.compile(
            "(?i)^(?:#{1,6}\\s|!\\[|<img\\b|<!--|!!!|---|\\x60{3}|~~~|\\{\\s*width=|\\|[\\s:|-]+\\|$)");
    private static final Pattern LINKS = Pattern.compile("!?\\[([^\\]]*)]\\([^)]*\\)|https?://\\S+");
    private final String input;
    private final SupportQuestion request;
    private final List<String> terms;
    private final List<String> subjects;
    private final List<String> actions;
    private final QuestionIntent.Kind kind;
    private final List<String> needs;
    private final List<String> constraints;
    private final boolean compound;

    private EvidencePlan(String input, SupportQuestion request, QuestionIntent intent) {
        this.input = input;
        this.request = request;
        var text = SupportQuestion.terminology(input);
        var words = new LinkedHashSet<String>();
        this.subjects = intent == null ? List.of() : intent.objects();
        this.actions = intent == null ? List.of() : intent.actions();
        this.kind = intent == null ? QuestionIntent.Kind.UNKNOWN : intent.intent();
        this.needs = intent == null ? List.of() : intent.needs();
        this.constraints = intent == null ? List.of() : intent.constraints();
        if (intent != null) {
            Stream.of(subjects, intent.actions(), intent.constraints()).flatMap(List::stream)
                    .map(SupportQuestion::terminology).filter(s -> s.length() >= 2).forEach(words::add);
        }
        request.terms().stream().sorted(Comparator.<String>comparingInt(text::indexOf).thenComparing(Comparator.naturalOrder()))
                .forEach(words::add);
        this.terms = words.stream().limit(24).toList();
        this.compound = subjects.size() > 1 || needs.size() > 1 || terms.size() >= 6;
    }

    public static EvidencePlan create(String input, SupportQuestion request, QuestionIntent intent) {
        if (request == null || request.symptom() || request.terms().isEmpty() || !request.codes().isEmpty()
                || input.length() > 480) return null;
        return new EvidencePlan(input, request, intent);
    }

    int limit() {
        return compound ? 50 : 30;
    }

    // Keep glossary precedence, the primary wording and the same expansion guards as regular search.
    List<RecallPlan.Query> expand(String primary, List<RecallPlan.Query> defaults) {
        if (!RecallPlan.eligible(input)) return List.of();
        var result = new ArrayList<>(defaults);
        if (!needs.isEmpty()) add(result, primary, "need", constrained(needs));
        String focus = subjects.isEmpty() ? String.join(" ", terms.stream().limit(8).toList())
                : constrained(Stream.concat(subjects.stream(), actions.stream()).toList());
        add(result, primary, "focus", focus);
        return result;
    }

    private String constrained(List<String> words) {
        var phrases = new LinkedHashSet<>(words);
        for (var constraint : constraints) {
            if (phrases.stream().noneMatch(s -> s.contains(constraint))) phrases.add(constraint);
        }
        return String.join(" ", phrases);
    }

    private static void add(List<RecallPlan.Query> routes, String primary, String kind, String query) {
        if (routes.size() >= 2 || query.isBlank() || query.equalsIgnoreCase(primary)
                || !RecallPlan.eligible(query) || routes.stream().anyMatch(q -> q.text().equalsIgnoreCase(query))) return;
        routes.add(new RecallPlan.Query(kind, query));
    }

    private record Passage(Match match, Set<String> hits, String body, double relevance) {}

    private Passage describe(Match match) {
        var doc = match.document();
        String heading = SupportQuestion.terminology((String) doc.getMetadata().getOrDefault("heading", ""));
        String body = doc.getText().lines().map(String::strip).filter(s -> !s.isBlank() && !NON_BODY.matcher(s).find())
                .collect(java.util.stream.Collectors.joining(" "));
        body = SupportQuestion.terminology(LINKS.matcher(body).replaceAll("$1"));
        var hits = new HashSet<String>();
        int context = 0;
        for (String term : terms) {
            if (body.contains(term)) hits.add(term);
            else if (heading.contains(term)) context++;
        }
        // Rank is a prior, not a confidence score. Headings locate a topic but are not proof.
        double prior = 1.0 / (1 + 0.07 * (match.ranking().rank() - 1));
        double relevance = body.isBlank() ? prior * 0.08
                : prior + (hits.size() + context * 0.25) / Math.sqrt(terms.size());
        return new Passage(match, hits, body, relevance);
    }

    record Ordered(List<Match> matches, Selection selection) {}

    Ordered order(List<Match> matches) {
        var pool = new ArrayList<>(matches.stream().map(this::describe).toList());
        var covered = new HashSet<String>();
        var bodies = new HashSet<String>();
        var ranked = new ArrayList<Match>();
        int max = compound ? 8 : 6;
        int depth = 0;
        // Greedy marginal coverage for the review window. Stable rank resolves ties.
        while (!pool.isEmpty() && depth < max) {
            var next = pool.stream().max(Comparator.comparingDouble(p -> {
                long gain = p.hits().stream().filter(t -> !covered.contains(t)).count();
                double score = p.relevance() + gain * 0.6 / Math.sqrt(terms.size());
                return bodies.contains(p.body()) ? score * 0.1 : score;
            })).orElseThrow();
            if (depth >= 5 && (next.body().isBlank() || bodies.contains(next.body())
                    || (!compound && covered.size() == terms.size()))) break;
            pool.remove(next);
            covered.addAll(next.hits());
            bodies.add(next.body());
            append(ranked, next.match());
            depth++;
        }
        pool.sort(Comparator.comparingDouble(Passage::relevance).reversed());
        for (var p : pool) append(ranked, p.match());
        var review = reviewRanks(ranked.subList(0, depth));
        return new Ordered(ranked, new Selection(limit(), depth, terms.size(), covered.size(), review));
    }

    private record Section(Object version, String path) {}

    // The documentation verifier must justify a response within one section. Never pool
    // incidental matches from unrelated versions into a single apparent proof.
    private List<Integer> reviewRanks(List<Match> window) {
        var groups = new java.util.LinkedHashMap<Section, List<Match>>();
        for (var m : window) {
            var doc = m.document();
            var meta = doc.getMetadata();
            var path = (String) meta.getOrDefault("heading", "");
            var section = new Section(meta.getOrDefault("versionId", doc.getId()),
                    path.isBlank() ? doc.getId() : path);
            groups.computeIfAbsent(section, k -> new ArrayList<>()).add(m);
        }
        // Measure overlap against user terms only. No synthetic query can satisfy the minimum.
        int count = request.terms().size();
        int minimum = Math.min(count, Math.max(2, (int) Math.ceil(count * 0.4)));
        double best = 0;
        List<Integer> selected = List.of();
        for (var group : groups.values()) {
            var pieces = group.stream().map(this::describe).filter(p -> !p.body().isBlank())
                    .filter(p -> request.overlap(p.body()) > 0).limit(4).toList();
            if (pieces.isEmpty()) continue;
            var text = pieces.stream().map(Passage::body).collect(java.util.stream.Collectors.joining("\n"));
            int hits = request.overlap(text);
            if (!request.matchesOptions(text)) continue;
            boolean object = subjects.stream().map(SupportQuestion::terminology).anyMatch(text::contains);
            boolean action = actions.stream().map(SupportQuestion::terminology).anyMatch(text::contains);
            // A named operation is stronger than the surrounding filler. Reward actual
            // instructions and avoid proposing a section about a different operation.
            boolean instruction = request.relevance(text) > hits;
            if (hits < minimum && !(object && action && instruction && hits >= 2)) continue;
            if (kind == QuestionIntent.Kind.CAPABILITY && actions.stream().anyMatch(a -> a.length() >= 3)
                    && !action && !instruction) continue;
            boolean procedural = kind == QuestionIntent.Kind.HOW_TO || kind == QuestionIntent.Kind.CONFIGURATION;
            if (procedural && !instruction && hits * 2 < count && !action) continue;
            // Prefer concentrated matches over many low-information fragments.
            int peak = pieces.stream().mapToInt(p -> request.overlap(p.body())).max().orElseThrow();
            double score = hits + peak + pieces.getFirst().relevance() + (object ? 1 : 0) + (action ? 1 : 0)
                    + (procedural && instruction ? 3 : 0);
            if (score > best) {
                best = score;
                selected = pieces.stream().map(p -> p.match().ranking().rank()).toList();
            }
        }
        return selected;
    }

    private static void append(List<Match> ranked, Match match) {
        var r = match.ranking();
        ranked.add(new Match(match.document(), new Ranking(ranked.size() + 1, r.mode(), r.vectorRank(),
                r.vectorScore(), r.bm25Rank(), r.bm25Score(), r.rrfScore(), r.rrfRank(), r.rerankScore())));
    }
}
