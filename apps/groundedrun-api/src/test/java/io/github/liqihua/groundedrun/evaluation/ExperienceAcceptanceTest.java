package io.github.liqihua.groundedrun.evaluation;

import io.github.liqihua.groundedrun.evaluation.EvaluationJobs.Job;
import io.github.liqihua.groundedrun.evaluation.EvaluationJobs.Result;
import io.github.liqihua.groundedrun.evaluation.Examples.Example;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ExperienceAcceptanceTest {
    private static final UUID CHUNK = UUID.randomUUID();

    private static Result row(int i, boolean assisted, boolean pass, Integer tokens, String status) {
        boolean abstain = i == 0;
        var example = new Example("question " + i, List.of(), "", abstain ? List.of() : List.of(CHUNK), abstain);
        int citations = abstain ? 0 : 1;
        var score = new Scoring.Score(status, status.equals("fallback"), pass, null,
                abstain ? pass : null, abstain ? null : 1.0, null, citations, citations, 1.0, null);
        return new Result(2 * i + (assisted ? 2 : 1), new UUID(0, i), "hybrid", example, null, "", score,
                assisted, assisted && i == 1 ? 1 : 0, tokens, 0);
    }

    private static List<Result> pairs() {
        var rows = new ArrayList<Result>();
        for (int i = 0; i < 20; i++) {
            rows.add(row(i, false, true, 100, i == 0 ? "insufficient" : "completed"));
            rows.add(row(i, true, true, 110, i == 0 ? "insufficient" : "completed"));
        }
        return rows;
    }

    private static ExperienceAcceptance evaluate(String status, List<Result> rows) {
        // The second strategy has no bearing on this strategy's denominator.
        var job = new Job(null, null, "", status, null, "", "", 80, 80,
                List.of("hybrid", "rerank"), null, null, 0.68, 1);
        return ExperienceComparison.of(job, "hybrid", rows).acceptance();
    }

    private static List<String> unmet(ExperienceAcceptance result) {
        return result.checks().stream().filter(c -> !c.met()).map(ExperienceAcceptance.Check::code).toList();
    }

    @Test
    void checksPairedTokenBudgetAndCoverageAtInclusiveBoundaries() {
        var rows = pairs();
        rows.set(5, row(2, true, true, null, "completed"));
        rows.set(6, row(3, false, true, null, "completed"));
        assertEquals("passed", evaluate("completed", rows).status());
        rows.set(9, row(4, true, true, 111, "completed"));
        var expensive = evaluate("completed", rows);
        assertEquals("failed", expensive.status());
        assertEquals(List.of("cost"), unmet(expensive));
        rows.set(9, row(4, true, true, null, "completed"));
        var sparse = evaluate("completed", rows);
        assertEquals("inconclusive", sparse.status());
        assertEquals(List.of("coverage"), unmet(sparse));
    }

    @Test
    void gainsNeverOffsetRegressionsEvenOnQuestionsWithoutHints() {
        var rows = pairs();
        rows.set(2, row(1, false, false, 100, "completed"));
        rows.set(5, row(2, true, false, 110, "completed"));
        var result = evaluate("completed", rows);
        assertEquals("failed", result.status());
        assertEquals(List.of("regressions"), unmet(result));
    }

    @Test
    void bothArmsMustRefuseAndLabelsCannotBeMissing() {
        var rows = pairs();
        rows.set(0, row(0, false, false, 100, "completed"));
        assertEquals(List.of("refusals"), unmet(evaluate("completed", rows)));
        rows.set(0, row(20, false, true, 100, "completed"));
        rows.set(1, row(20, true, true, 110, "completed"));
        assertEquals("inconclusive", evaluate("completed", rows).status());
    }

    @Test
    void unfinishedHiddenFailedAndFallbackPairsCannotPass() {
        var rows = pairs();
        assertEquals("pending", evaluate("running", rows).status());
        assertEquals("inconclusive", evaluate("cancelled", rows).status());
        assertEquals("inconclusive", evaluate("completed", rows.subList(1, rows.size())).status());
        for (String status : List.of("failed", "fallback")) {
            rows.set(7, row(3, true, false, null, status));
            var result = evaluate("completed", rows);
            assertEquals("inconclusive", result.status());
            assertEquals(List.of("complete"), unmet(result));
        }
    }
}
