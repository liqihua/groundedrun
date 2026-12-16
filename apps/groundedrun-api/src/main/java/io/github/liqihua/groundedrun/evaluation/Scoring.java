package io.github.liqihua.groundedrun.evaluation;

import io.github.liqihua.groundedrun.chat.EvaluationChat.Outcome;
import io.github.liqihua.groundedrun.evaluation.Examples.Example;

import java.text.Normalizer;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;

final class Scoring {
    private Scoring() {}

    record Score(String status, boolean fallback, boolean passed, Boolean answerMatch, Boolean refused,
                 Double recall, Double reciprocalRank, int correctCitations, int citations, Double durationMs) {}
    record Summary(String strategy, int measured, int failed, int fallback, Double passRate, Double recall,
                   Double mrr, Double citationPrecision, Double refusalAccuracy, Double averageMs, Double p95Ms) {}

    static Score score(Example example, Outcome run) {
        Set<String> targets = new HashSet<>();
        example.expectedChunkIds().forEach(id -> targets.add(id.toString()));
        Set<String> retrieved = new HashSet<>();
        int best = Integer.MAX_VALUE;
        for (var ranking : run.rankings()) {
            for (int i = 0; i < Math.min(5, ranking.size()); i++) {
                if (targets.contains(ranking.get(i))) {
                    retrieved.add(ranking.get(i));
                    best = Math.min(best, i+1);
                }
            }
        }
        boolean answered = run.status().equals("completed");
        boolean insufficient = run.status().equals("insufficient") && run.citations().isEmpty();
        Boolean match = example.expectedAnswer().isEmpty() ? null :
                answered && containsAnswer(run.answer(), example.expectedAnswer());
        int correct = (int) run.citations().stream().filter(targets::contains).count();
        boolean cites = targets.isEmpty() || (correct == targets.size() && correct == run.citations().size());
        boolean passed = example.abstain() ? insufficient : answered && cites && !Boolean.FALSE.equals(match);
        return new Score(run.status(), run.fallback(), passed, match, example.abstain() ? insufficient : null,
                targets.isEmpty() ? null : (double) retrieved.size()/targets.size(),
                targets.isEmpty() ? null : (retrieved.isEmpty() ? 0.0 : 1.0/best),
                correct, targets.isEmpty() ? 0 : run.citations().size(), run.durationMs());
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("\\[\\d+\\]|\\s+", "");
    }

    private static boolean containsAnswer(String answer, String expected) {
        String key = normalize(expected);
        if (key.isEmpty()) return false;
        String left = Character.isDigit(key.charAt(0)) ? "(?<![\\d.])" : "";
        String right = Character.isDigit(key.charAt(key.length()-1)) ? "(?!\\d|\\.\\d)" : "";
        return Pattern.compile(left + Pattern.quote(key) + right).matcher(normalize(answer)).find();
    }

    static Summary summarize(String strategy, List<Score> all) {
        var valid = all.stream().filter(s -> !s.status().equals("failed") && !s.fallback()).toList();
        int failed = (int) all.stream().filter(s -> s.status().equals("failed")).count();
        int references = valid.stream().mapToInt(Score::citations).sum();
        var times = valid.stream().map(Score::durationMs).filter(Objects::nonNull).sorted().toList();
        return new Summary(strategy, valid.size(), failed, all.size()-failed-valid.size(),
                mean(valid, s -> s.passed() ? 1.0 : 0.0), mean(valid, Score::recall), mean(valid, Score::reciprocalRank),
                references == 0 ? null : (double)valid.stream().mapToInt(Score::correctCitations).sum()/references,
                mean(valid, s -> s.refused() == null ? null : (s.refused() ? 1.0 : 0.0)),
                mean(valid, Score::durationMs), times.isEmpty() ? null : times.get((int)Math.ceil(times.size()*0.95)-1));
    }

    private static Double mean(List<Score> rows, Function<Score,Double> value) {
        var avg = rows.stream().map(value).filter(Objects::nonNull).mapToDouble(Double::doubleValue).average();
        return avg.isPresent() ? avg.getAsDouble() : null;
    }
}
