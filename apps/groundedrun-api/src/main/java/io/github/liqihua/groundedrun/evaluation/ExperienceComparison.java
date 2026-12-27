package io.github.liqihua.groundedrun.evaluation;

import io.github.liqihua.groundedrun.evaluation.EvaluationJobs.Result;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/** Only compare the intersection of visible, completed, non-fallback case revisions. */
record ExperienceComparison(String strategy, int measured, int failed, int fallback, int improved, int regressed,
                            int hits, int tokenPairs, Side baseline, Side assisted, ExperienceAcceptance acceptance) {
    record Side(Scoring.Summary metrics, Double hitRate, Double citationMatchRate, Double answerMatchRate,
                Double averageTokens) {}

    static ExperienceComparison of(EvaluationJobs.Job job, String strategy, List<Result> visible) {
        Map<UUID, Result> controls = new HashMap<>();
        for (var row : visible) {
            if (row.strategy().equals(strategy) && !row.assisted()) controls.put(row.caseId(), row);
        }
        var off = new ArrayList<Result>();
        var on = new ArrayList<Result>();
        int failed = 0, fallback = 0, improved = 0, regressed = 0, hits = 0, tokenPairs = 0;
        long offTokens = 0, onTokens = 0;
        for (var row : visible) {
            if (!row.assisted() || !row.strategy().equals(strategy)) continue;
            var control = controls.get(row.caseId());
            if (control == null) continue;
            var before = control.score();
            var after = row.score();
            if (before.status().equals("failed") || after.status().equals("failed")) {
                failed++;
                continue;
            }
            if (before.fallback() || after.fallback()) {
                fallback++;
                continue;
            }
            off.add(control);
            on.add(row);
            if (!before.passed() && after.passed()) improved++;
            if (before.passed() && !after.passed()) regressed++;
            if (row.experienceHits() > 0) hits++;
            if (control.tokens() != null && row.tokens() != null) {
                tokenPairs++;
                offTokens += control.tokens();
                onTokens += row.tokens();
            }
        }
        var baseline = side(strategy, off, offTokens, tokenPairs);
        var assisted = side(strategy, on, onTokens, tokenPairs);
        return new ExperienceComparison(strategy, on.size(), failed, fallback, improved, regressed, hits, tokenPairs,
                baseline, assisted, ExperienceAcceptance.evaluate(job, hits, regressed, tokenPairs, baseline, assisted));
    }

    private static Side side(String strategy, List<Result> rows, long tokens, int tokenPairs) {
        var scores = rows.stream().map(Result::score).toList();
        var labeled = rows.stream().filter(r -> !r.example().expectedChunkIds().isEmpty()).toList();
        var phrases = scores.stream().filter(s -> s.answerMatch() != null).toList();
        return new Side(Scoring.summarize(strategy, scores), rate(labeled, r -> r.score().recall() > 0),
                rate(labeled, r -> r.score().correctCitations() == r.example().expectedChunkIds().size()
                        && r.score().citations() == r.score().correctCitations()),
                rate(phrases, Scoring.Score::answerMatch), tokenPairs == 0 ? null : (double) tokens / tokenPairs);
    }

    private static <T> Double rate(List<T> rows, Predicate<T> matches) {
        return rows.isEmpty() ? null : (double) rows.stream().filter(matches).count() / rows.size();
    }
}
