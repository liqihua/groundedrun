package io.github.liqihua.groundedrun.retrieval;

import io.github.liqihua.groundedrun.retrieval.SearchResult.Match;
import io.github.liqihua.groundedrun.retrieval.SearchResult.Position;
import io.github.liqihua.groundedrun.retrieval.SearchResult.Ranking;
import io.github.liqihua.groundedrun.retrieval.SearchResult.Route;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Each query gets one vote per authorized chunk, regardless of how many channels returned it. */
final class RouteFusion {
    record Result(List<Match> matches, Map<String, List<Position>> origins) {}
    private static final Pattern MARKUP = Pattern.compile("(?m)^\\s*(?:#{1,6}\\s|!\\[|!!!|---|\\x60{3}|~~~|<[^>]+>)");
    private static final Pattern WORD = Pattern.compile("(?i)[a-z][a-z0-9_]{2,}|\\p{IsHan}{2,}");

    private static final class Vote {
        final Match first;
        final List<Position> origins = new ArrayList<>();
        double score;

        Vote(Match first) {
            this.first = first;
        }

        void add(Route route, Ranking r) {
            origins.add(new Position(route.kind(), r.vectorRank(), r.bm25Rank(), r.rank()));
            double weight = switch (route.kind()) {
                case "primary" -> 1.0;
                case "related" -> 0.55;
                default -> 0.9;
            };
            score += weight / (10 + r.rank());
        }

        void preferBody(List<String> terms) {
            String body = first.document().getText().strip();
            // A figure or a bare heading can rank highly because the index contains its parent title.
            // Score literal matches in the actual text independently from matches in the title.
            if (body.lines().allMatch(line -> line.isBlank() || MARKUP.matcher(line).find())) {
                score *= 0.45;
                return;
            }
            String lower = body.toLowerCase(java.util.Locale.ROOT);
            long n = terms.stream().filter(lower::contains).limit(5).count();
            score *= 1 + n * 0.12;
            // Strong exact identifiers such as a provider name must not lose to a generic template
            // that matches the category on both channels.
            if (terms.stream().filter(t -> t.matches("[a-z][a-z0-9_-]{2,}"))
                    .anyMatch(t -> Pattern.compile("(?<![a-z0-9])" + Pattern.quote(t) + "(?![a-z0-9])")
                            .matcher(lower).find())) score *= 1.4;
        }
    }

    static Result merge(List<Route> routes, List<List<Match>> lists) {
        var votes = new LinkedHashMap<String, Vote>();
        for (int i = 0; i < lists.size(); i++) {
            for (var match : lists.get(i)) {
                var vote = votes.computeIfAbsent(match.document().getId(), key -> new Vote(match));
                vote.add(routes.get(i), match.ranking());
            }
        }
        var terms = routes.stream().skip(1)
                .flatMap(route -> WORD.matcher(route.query().toLowerCase(java.util.Locale.ROOT)).results())
                .map(m -> m.group()).distinct().limit(24).toList();
        var ordered = new ArrayList<>(votes.values());
        if (routes.size() > 1) {
            ordered.forEach(v -> v.preferBody(terms));
            ordered.sort(Comparator.comparingDouble((Vote v) -> v.score).reversed());
        }
        var matches = new ArrayList<Match>();
        var origins = new LinkedHashMap<String, List<Position>>();
        for (var vote : ordered) {
            var doc = vote.first.document();
            origins.put(doc.getId(), List.copyOf(vote.origins));
            if (routes.size() == 1) {
                matches.add(vote.first);
                continue;
            }
            var first = vote.first.ranking();
            int rank = matches.size() + 1;
            var ranking = new Ranking(rank, first.mode(), first.vectorRank(), first.vectorScore(),
                    first.bm25Rank(), first.bm25Score(), vote.score, rank, null);
            matches.add(new Match(doc.mutate().score(vote.score).build(), ranking));
        }
        return new Result(matches, origins);
    }

    private RouteFusion() {}
}
