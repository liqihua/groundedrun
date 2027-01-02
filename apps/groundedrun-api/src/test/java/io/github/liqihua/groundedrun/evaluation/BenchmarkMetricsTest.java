package io.github.liqihua.groundedrun.evaluation;

import io.github.liqihua.groundedrun.chat.EvaluationChat;
import io.github.liqihua.groundedrun.tracing.TraceMetrics;
import org.junit.jupiter.api.Test;

import java.util.*;

import static io.github.liqihua.groundedrun.evaluation.BenchmarkMetrics.*;
import static org.junit.jupiter.api.Assertions.*;

class BenchmarkMetricsTest {
    private static final UUID ID = UUID.randomUUID();
    private static final UUID A = UUID.randomUUID();
    private static final UUID B = UUID.randomUUID();
    private static final TraceMetrics.Usage ZERO = new TraceMetrics.Usage(0,0,0,0,0,0,0,"0",0,0,0);
    private static final EvidenceScore EMPTY = new EvidenceScore(List.of(),null);
    private static final Regression.Request LIMIT = new Regression.Request(ID,"a","b",0,10,10,10);

    @Test
    void splitEvidenceRetainsBestRanksButRequiresAllTargetsAtEachStage() {
        String a = A.toString(), b = B.toString();
        var example = new Examples.Example("test",List.of(),"",List.of(A,B),false);
        var signals = new EvaluationChat.Signals(Set.of(a,b),Set.of(a),Set.of(),Set.of(),null,null,false);
        var ranks = List.of(List.of(a,a),List.of("1","2","3","4","5",b));
        var run = new EvaluationChat.Outcome(ID,"completed","",List.of(),List.of(a),false,1d,signals,ranks);
        var proof = EvidenceScore.of(example,run);
        assertEquals(0.5,proof.recall(5));
        assertEquals(1,proof.recall(10));
        assertEquals(1,proof.recall(20));
        assertEquals(1/(1+Math.log(2)/Math.log(3)),proof.ndcg10(),1e-12);
        var row = new Row(1,"a",ID,ID,"completed",false,false,true,proof,1,null,null,null,ZERO);
        var totals = side("a",List.of(row));
        assertEquals(1,totals.reviewed());
        assertEquals(0,totals.accepted());
        assertEquals(0,totals.cited());
        assertNull(totals.accuracy());
        assertNull(totals.citationAccuracy());
    }

    @Test
    void useQuestionDenominatorForAccuracyAndReferenceDenominatorForSupport() {
        var yes = new Review(1,true,List.of(true,true),"ok",null);
        var no = new Review(1,false,List.of(false),"incorrect",null);
        var result = side("a",List.of(
                new Row(1,"a",A,A,"completed",false,false,false,EMPTY,2,yes,null,null,ZERO),
                new Row(2,"a",B,B,"completed",false,false,false,EMPTY,1,no,null,null,ZERO),
                new Row(3,"a",ID,ID,"insufficient",false,false,false,EMPTY,0,null,null,null,ZERO),
                refusal(ZERO)));
        assertEquals(1d/3,result.accuracy());
        assertEquals(2d/3,result.citationAccuracy());
        assertEquals(1,result.falseRefusals());
        assertEquals(0,result.falseAnswers());
        assertNull(result.recall5());
        assertNull(result.completion());
    }

    private static Row refusal(TraceMetrics.Usage bill) {
        return new Row(4,"a",ID,ID,"insufficient",false,true,false,EMPTY,0,null,null,null,bill);
    }

    @Test
    void growthFromZeroAndMissingBillingAreDifferent() {
        var paid = new TraceMetrics.Usage(1,0,0,0,0,1,1,"0.000000000001",0,0,0);
        var unknown = new TraceMetrics.Usage(1,0,0,1,0,0,0,"0",0,0,0);
        var baseline = List.of(refusal(ZERO));
        var result = Regression.compare(LIMIT,baseline,List.of(refusal(paid)));
        assertEquals("failed",result.status());
        assertEquals(3,result.reasons().size());
        assertEquals("0.000000000001",result.changes().getFirst().cost());
        var incomplete = Regression.compare(LIMIT,baseline,List.of(refusal(unknown)));
        assertEquals("inconclusive",incomplete.status());
        assertNull(incomplete.changes().getFirst().cost());
        assertNull(incomplete.changes().getFirst().tokens());
    }

    @Test
    void falseAnswerAlwaysFailsEvenWithoutCostGrowth() {
        var wrong = new Row(1,"b",ID,ID,"completed",false,true,false,EMPTY,1,null,null,null,ZERO);
        var regression = Regression.compare(LIMIT,List.of(refusal(ZERO)),List.of(wrong));
        assertEquals("failed",regression.status());
        assertEquals(1,regression.candidate().falseAnswers());
        assertTrue(regression.changes().getFirst().regressed());
    }
}
