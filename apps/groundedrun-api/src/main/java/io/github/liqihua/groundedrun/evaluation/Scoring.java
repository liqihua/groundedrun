package io.github.liqihua.groundedrun.evaluation;

import io.github.liqihua.groundedrun.chat.EvaluationChat.Outcome;
import io.github.liqihua.groundedrun.evaluation.Examples.Example;

import java.text.Normalizer;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;

final class Scoring {
    private Scoring() {}

    // Only observable signals go into the report. Never use a model to guess a cause.
    record Diagnosis(String stage, String reason) {}
    record Score(String status, boolean fallback, boolean passed, Boolean answerMatch, Boolean refused,
                 Double recall, Double reciprocalRank, int correctCitations, int citations, Double durationMs, Diagnosis diagnosis) {}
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
                correct, targets.isEmpty() ? 0 : run.citations().size(), run.durationMs(),
                diagnose(run, targets, example.abstain(), passed, cites));
    }

    private static Diagnosis diagnose(Outcome run, Set<String> targets, boolean abstain, boolean passed, boolean cites) {
        var signals = run.signals();
        if ("failed".equals(run.status())) {
            return new Diagnosis("execution", signals.failedStage() == null ? "运行失败，需检查运行记录"
                    : "执行失败，异常阶段为 " + signals.failedStage());
        }
        if (run.fallback()) {
            return switch (Objects.toString(signals.fallbackStage(), "")) {
                case "experience" -> new Diagnosis("experience", "经验检索回退，未按预定策略执行");
                case "rewrite" -> new Diagnosis("rewrite", "改写超时、不可用或未通过校验，已回退");
                case "retrieval" -> new Diagnosis("retrieval", "重排不可用，已回退到基础检索");
                default -> new Diagnosis("manual", "策略回退，需核对运行记录");
            };
        }
        if (passed) return null;
        if (signals.citationRejected()) return new Diagnosis("citation", "生成后未通过引用、段落或数值校验");
        if (abstain) return new Diagnosis("review", "预期拒答，但核验采纳了证据并给出回答，请复核标注和原句");
        if (targets.isEmpty()) return new Diagnosis("manual", "未标注预期片段，无法区分检索、核验或生成问题");
        if (!signals.reviewed().containsAll(targets)) {
            if (targets.stream().anyMatch(id -> !signals.reviewed().contains(id)
                    && signals.originalHits().contains(id) && !signals.rewrittenHits().contains(id))) {
                return new Diagnosis("rewrite", "原问前五命中而改写结果未命中，目标未进入核验，疑似改写偏离");
            }
            boolean found = targets.stream().allMatch(id -> run.rankings().stream().anyMatch(hits -> hits.contains(id)));
            return new Diagnosis("retrieval", found ? "命中目标片段，但候选筛选后未全部进入核验"
                    : "各次检索的前五条结果合并后仍缺少预期片段");
        }
        if (!signals.accepted().containsAll(targets)) {
            return new Diagnosis("review", "预期片段已进入核验，但未全部采纳，请检查原句是否直接支持");
        }
        if ("insufficient".equals(run.status())) return new Diagnosis("generation", "已采纳预期片段，生成时仍未给出有效回答");
        if (!cites) return new Diagnosis("citation", "已采纳预期片段，最终引用与标注不一致");
        return new Diagnosis("generation", "引用符合标注，回答未命中预期短语，请核对同义表达");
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
