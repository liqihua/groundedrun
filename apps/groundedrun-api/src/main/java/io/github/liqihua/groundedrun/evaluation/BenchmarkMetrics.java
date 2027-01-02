package io.github.liqihua.groundedrun.evaluation;

import io.github.liqihua.groundedrun.agent.AgentBenchmark;
import io.github.liqihua.groundedrun.tracing.TraceMetrics;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.function.Predicate;

/** All samples stay in their assigned cohort. A pending judgment cannot silently improve a rate. */
final class BenchmarkMetrics {
    private BenchmarkMetrics() {}

    record Review(int revision, boolean correct, List<Boolean> supported, String note, OffsetDateTime reviewedAt) {}
    record Row(int position, String arm, UUID caseId, UUID runId, String status, boolean fallback,
               boolean abstain, boolean labeled, EvidenceScore proof, int references, Review review,
               AgentBenchmark.Sample task, AgentBenchmark.Grade grade, TraceMetrics.Usage usage) {
        boolean agent() { return task != null; }
        boolean answered() { return "completed".equals(status); }
        boolean pending() { return !agent() && !abstain && answered() && review == null; }
        boolean refusal() { return "insufficient".equals(status) && references == 0; }
        boolean successful() {
            if (agent()) return grade != null && grade.passed();
            if (abstain) return refusal();
            return answered() && review != null && review.correct();
        }
        boolean missing() {
            return (!agent() && proof == null) || usage.pending() > 0 || usage.missing() > 0;
        }
        Object key() { return agent() ? task : caseId; }
    }
    record Totals(long calls, long inputTokens, long outputTokens, long embeddings, long blocked,
                  String cost, int unknown) {
        long tokens() { return inputTokens + outputTokens; }
    }
    record Side(String arm, int count, int errors, int fallbacks, int labeled, int answerable, int pending,
                int references, int abstentions, int falseAnswers, int falseRefusals,
                Double recall5, Double recall10, Double recall20, Double ndcg10,
                Double reviewed, Double accepted, Double cited, Double accuracy,
                Double citationAccuracy, Double completion, Totals totals) {}

    static Side side(String arm, List<Row> rows) {
        var targets = rows.stream().filter(Row::labeled).toList();
        var answers = rows.stream().filter(r -> !r.agent() && !r.abstain).toList();
        var tasks = rows.stream().filter(Row::agent).toList();
        // References on an abstention control are unsupported by definition.
        int refs = rows.stream().mapToInt(Row::references).sum();
        int pending = count(answers,Row::pending);
        long supported = answers.stream().map(Row::review).filter(Objects::nonNull)
                .flatMap(r -> r.supported.stream()).filter(Boolean.TRUE::equals).count();
        var evidence = targets.stream().map(Row::proof).filter(Objects::nonNull).toList();
        boolean measured = !targets.isEmpty() && evidence.size() == targets.size();
        var total = new Totals(rows.stream().mapToLong(r -> r.usage.calls()).sum(),
                rows.stream().mapToLong(r -> r.usage.inputTokens()).sum(),
                rows.stream().mapToLong(r -> r.usage.outputTokens()).sum(),
                rows.stream().mapToLong(r -> r.usage.embeddings()).sum(),
                rows.stream().mapToLong(r -> r.usage.blocked()).sum(),
                rows.stream().map(r -> new BigDecimal(r.usage.knownCost())).reduce(BigDecimal.ZERO,BigDecimal::add).toPlainString(),
                count(rows,Row::missing));
        return new Side(arm,rows.size(),
                count(rows,r -> Set.of("failed","blocked","cancelled","no_tools").contains(r.status)),
                count(rows, Row::fallback), targets.size(),answers.size(),pending,refs,count(rows,Row::abstain),
                count(rows,r -> r.abstain && r.answered()),count(answers, Row::refusal),
                measured ? recall(evidence,5) : null, measured ? recall(evidence,10) : null,
                measured ? recall(evidence,20) : null,
                measured ? evidence.stream().mapToDouble(EvidenceScore::ndcg10).average().orElseThrow() : null,
                measured ? complete(evidence,EvidenceScore.Target::reviewed) : null,
                measured ? complete(evidence,EvidenceScore.Target::accepted) : null,
                measured ? complete(evidence,EvidenceScore.Target::cited) : null,
                pending == 0 ? rate(answers) : null, pending > 0 || refs == 0 ? null : (double)supported/refs,
                rate(tasks),total);
    }

    private static int count(List<Row> rows, Predicate<Row> predicate) {
        return (int) rows.stream().filter(predicate).count();
    }

    private static Double rate(List<Row> rows) {
        return rows.isEmpty() ? null : (double)count(rows,Row::successful)/rows.size();
    }

    private static double recall(List<EvidenceScore> rows, int k) {
        return rows.stream().mapToDouble(e -> e.recall(k)).average().orElseThrow();
    }

    private static double complete(List<EvidenceScore> rows, Predicate<EvidenceScore.Target> test) {
        return (double)rows.stream().filter(e -> e.targets().stream().allMatch(test)).count()/rows.size();
    }
}
