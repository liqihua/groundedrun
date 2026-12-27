package io.github.liqihua.groundedrun.evaluation;

import io.github.liqihua.groundedrun.evaluation.EvaluationJobs.Job;
import io.github.liqihua.groundedrun.evaluation.ExperienceComparison.Side;

import java.util.ArrayList;
import java.util.List;

/** A reliability check on the currently visible pairs. It does not measure causal improvement. */
record ExperienceAcceptance(String version, String status, List<Check> checks) {
    private static final String VERSION = "reliability-v1";

    record Check(String code, String label, Double actual, String unit, String operator, double threshold, boolean met) {
        static Check minimum(String code, String label, Double value, String unit, double limit) {
            return new Check(code, label, value, unit, ">=", limit, value != null && value >= limit);
        }

        static Check maximum(String code, String label, Double value, String unit, double limit) {
            return new Check(code, label, value, unit, "<=", limit, value != null && value <= limit);
        }
    }

    static ExperienceAcceptance evaluate(Job job, int hits, int regressed, int tokenPairs, Side off, Side on) {
        if (job.status().equals("queued") || job.status().equals("running")) {
            return new ExperienceAcceptance(VERSION, "pending", List.of());
        }
        int expected = job.total() / job.strategies().size() / 2;
        int measured = on.metrics().measured();
        var checks = new ArrayList<Check>();
        checks.add(Check.minimum("complete", "有效配对数（须达到计划数）", (double) measured, "count", expected));
        checks.add(Check.minimum("sample", "有效样本数", (double) measured, "count", 10));
        checks.add(Check.minimum("hits", "命中经验的题数", (double) hits, "count", 1));
        checks.add(Check.minimum("coverage", "双侧 Token 覆盖率",
                measured == 0 ? null : (double) tokenPairs / measured, "rate", 0.90));
        boolean complete = job.status().equals("completed") && job.done() == job.total()
                && measured == expected && checks.stream().allMatch(Check::met);

        // Neither arm may compensate for the other. An unlabelled metric has no denominator.
        checks.add(Check.minimum("pass", "两组通过率较低值",
                lower(off.metrics().passRate(), on.metrics().passRate()), "rate", 0.95));
        checks.add(Check.minimum("citations", "两组引用完全匹配率较低值",
                lower(off.citationMatchRate(), on.citationMatchRate()), "rate", 0.95));
        checks.add(Check.minimum("refusals", "两组拒答正确率较低值",
                lower(off.metrics().refusalAccuracy(), on.metrics().refusalAccuracy()), "rate", 1.0));
        checks.add(Check.maximum("regressions", "开启后转为未通过", (double) regressed, "count", 0));
        Double base = off.averageTokens();
        Double cost = base == null || base <= 0 || on.averageTokens() == null ? null : on.averageTokens() / base;
        checks.add(Check.maximum("cost", "平均 Token 开启 / 关闭", cost, "rate", 1.10));

        String status = "inconclusive";
        if (complete && checks.stream().noneMatch(check -> check.actual() == null)) {
            status = checks.stream().allMatch(Check::met) ? "passed" : "failed";
        }
        return new ExperienceAcceptance(VERSION, status, List.copyOf(checks));
    }

    private static Double lower(Double a, Double b) {
        return a == null || b == null ? null : Math.min(a, b);
    }
}
