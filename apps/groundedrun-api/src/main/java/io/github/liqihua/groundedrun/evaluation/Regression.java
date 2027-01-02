package io.github.liqihua.groundedrun.evaluation;

import java.math.BigDecimal;
import java.util.*;

import static io.github.liqihua.groundedrun.evaluation.BenchmarkMetrics.*;
import static io.github.liqihua.groundedrun.evaluation.Examples.*;

/** Compare only identical case revisions or identical Agent tasks and ordered assertions. */
final class Regression {
    private Regression() {}
    record Request(UUID baselineJob, String baseline, String candidate, Integer qualityDrop,
                   Integer costGrowth, Integer tokenGrowth, Integer callGrowth) {
        void validate() {
            if (baselineJob == null || baseline == null || candidate == null ||
                    invalid(qualityDrop,100) || invalid(costGrowth,1000) || invalid(tokenGrowth,1000) ||
                    invalid(callGrowth,1000)) throw bad("请选择对照组、候选组和有效的回归阈值");
        }
        private static boolean invalid(Integer n, int max) { return n == null || n<0 || n>max; }
    }
    record Delta(int position, int baselinePosition, int revision, int baselineRevision,
                 boolean regressed, long calls, Long tokens, String cost) {}
    record Result(String status, List<String> reasons, Side baseline, Side candidate, List<Delta> changes) {}

    static Result compare(Request request, List<Row> before, List<Row> after) {
        var lookup = new HashMap<Object,Row>();
        before.forEach(row -> lookup.put(row.key(),row));
        if (after.isEmpty() || before.size() != after.size() || lookup.size() != before.size())
            throw conflict("缺少完整的同题对照数据");
        var changes = new ArrayList<Delta>();
        for (var row : after) {
            var base = lookup.remove(row.key());
            if (base == null) throw conflict("样例版本、任务或预期步骤有变化，请使用同一批样例重新评测");
            var x = base.usage();
            var y = row.usage();
            boolean known = !row.missing() && !base.missing();
            changes.add(new Delta(row.position(),base.position(),
                    row.review()==null ? 0 : row.review().revision(),
                    base.review()==null ? 0 : base.review().revision(),
                    !row.pending() && base.successful() && !row.successful(),
                    y.calls()-x.calls(), known ? (y.inputTokens()+y.outputTokens()-x.inputTokens()-x.outputTokens()) : null,
                    known ? new BigDecimal(y.knownCost()).subtract(new BigDecimal(x.knownCost())).toPlainString() : null));
        }
        var a = side(request.baseline,before);
        var b = side(request.candidate,after);
        var reasons = new ArrayList<String>();
        if (a.pending()+b.pending() > 0) reasons.add("请完成两组的回答与引用复核");
        if (a.totals().unknown()+b.totals().unknown() > 0) reasons.add("用量缺失、待结算或历史任务缺少观测，请重新评测");
        if (a.errors()+b.errors()+a.fallbacks()+b.fallbacks()+a.totals().blocked()+b.totals().blocked() > 0)
            reasons.add("存在执行异常、模型拦截或策略回退");
        if (!reasons.isEmpty()) return new Result("inconclusive",reasons,a,b,changes);
        int drop = request.qualityDrop;
        quality(reasons,"Recall@5",a.recall5(),b.recall5(),drop);
        quality(reasons,"采纳证据完整率",a.accepted(),b.accepted(),drop);
        quality(reasons,"引用完整率",a.cited(),b.cited(),drop);
        quality(reasons,"回答正确率",a.accuracy(),b.accuracy(),drop);
        quality(reasons,"引用准确率",a.citationAccuracy(),b.citationAccuracy(),drop);
        quality(reasons,"多步骤完成率",a.completion(),b.completion(),drop);
        if (b.falseAnswers()>0) reasons.add("资料不足时出现错误作答");
        var x = a.totals();
        var y = b.totals();
        growth(reasons,"模型费用",new BigDecimal(x.cost()),new BigDecimal(y.cost()),request.costGrowth);
        growth(reasons,"聊天 Token",BigDecimal.valueOf(x.tokens()),BigDecimal.valueOf(y.tokens()),request.tokenGrowth);
        growth(reasons,"聊天调用次数",BigDecimal.valueOf(x.calls()),BigDecimal.valueOf(y.calls()),request.callGrowth);
        return new Result(reasons.isEmpty() ? "passed" : "failed",reasons,a,b,changes);
    }

    private static void quality(List<String> reasons, String label, Double a, Double b, int drop) {
        if (a != null && (b == null || (a-b)*100 > drop + 1e-9)) reasons.add(label + "下降或缺失");
    }

    private static void growth(List<String> reasons, String label, BigDecimal a, BigDecimal b, int max) {
        // No division. A positive amount exceeds any percentage allowance on a zero baseline.
        if (b.movePointRight(2).compareTo(a.multiply(BigDecimal.valueOf(100L+max)))>0)
            reasons.add(label + "增长超限");
    }
}
