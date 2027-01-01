package io.github.liqihua.groundedrun.agent;

import java.util.List;
import java.util.function.IntFunction;
import java.util.stream.Collectors;

import static io.github.liqihua.groundedrun.agent.HistoryCondition.Decision.*;

/** The ordinal identifies a status observation in this plan, never an ID supplied by a model. */
record HistoryGuard(Operator operator, List<Term> terms) {
    enum Operator { ALL, ANY }
    record Term(int target, HistoryCondition condition) {}

    HistoryGuard {
        terms = List.copyOf(terms);
        if (operator == null || terms.isEmpty() || terms.size() > 2
                || terms.stream().anyMatch(t -> t.target < 1 || t.target > 2 || t.condition == null))
            throw new IllegalArgumentException("无效的历史查询条件");
    }

    static HistoryGuard single(int target, HistoryCondition condition) {
        return new HistoryGuard(Operator.ALL, List.of(new Term(target, condition)));
    }

    List<Integer> targets() {
        return terms.stream().map(Term::target).distinct().toList();
    }

    HistoryCondition.Decision evaluate(IntFunction<KnowledgeTools.Status> observed) {
        // A failed parse often leaves indexing pending. False AND unknown and true OR unknown are decisive.
        boolean pending = false;
        for (var term : terms) {
            var result = term.condition.evaluate(observed.apply(term.target));
            if (operator == Operator.ALL && result == SKIP) return SKIP;
            if (operator == Operator.ANY && result == MATCH) return MATCH;
            if (result == UNKNOWN) pending = true;
        }
        if (pending) return UNKNOWN;
        return operator == Operator.ALL ? MATCH : SKIP;
    }

    String label(boolean multiple) {
        return terms.stream().map(t -> (multiple ? "文档 " + t.target + " " : "") + t.condition.label)
                .collect(Collectors.joining(operator == Operator.ALL ? "且" : "或"));
    }
}
