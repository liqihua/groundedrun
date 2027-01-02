package io.github.liqihua.groundedrun.tracing;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

@Component
public class TraceMetrics {
    public record Thresholds(long slowMs, BigDecimal highCost, int failurePercent) {}
    public record Usage(long calls, long blocked, long pending, long missing, long errors, long inputTokens,
                        long outputTokens, String knownCost, long embeddings, long embeddingTokens,
                        long embeddingMissing) {}

    // Aggregate the ledger once. A graph span and its model call describe the same spend.
    public static final String TOTALS = """
            count(*) FILTER (WHERE kind='CHAT' AND status<>'BLOCKED') calls,
            count(*) FILTER (WHERE status='BLOCKED') blocked,
            count(*) FILTER (WHERE status='RUNNING') pending,
            count(*) FILTER (WHERE kind='CHAT' AND status NOT IN ('BLOCKED','RUNNING') AND cost IS NULL) missing,
            count(*) FILTER (WHERE status IN ('FAILED','CANCELLED','INTERRUPTED')) errors,
            sum(input_tokens) FILTER (WHERE kind='CHAT') inputs,
            sum(output_tokens) FILTER (WHERE kind='CHAT') outputs,
            sum(cost) spend,
            count(*) FILTER (WHERE kind='EMBEDDING') embeddings,
            sum(input_tokens) FILTER (WHERE kind='EMBEDDING') embedding_tokens,
            count(*) FILTER (WHERE kind='EMBEDDING' AND input_tokens IS NULL) embedding_missing
            """;

    private final Thresholds limits;

    TraceMetrics(@Value("${groundedrun.trace.slow-ms:10000}") long slowMs,
                 @Value("${groundedrun.trace.high-cost:0.10}") BigDecimal highCost,
                 @Value("${groundedrun.trace.failure-percent:5}") int failurePercent) {
        if (slowMs <= 0 || highCost.signum() <= 0 || failurePercent < 1 || failurePercent > 100)
            throw new IllegalArgumentException("请检查追踪告警阈值");
        limits = new Thresholds(slowMs, highCost, failurePercent);
    }

    public Thresholds limits() { return limits; }

    public static Usage usage(ResultSet r) throws SQLException {
        var amount = r.getBigDecimal("spend");
        return new Usage(r.getLong("calls"), r.getLong("blocked"), r.getLong("pending"), r.getLong("missing"),
                r.getLong("errors"), r.getLong("inputs"), r.getLong("outputs"),
                amount == null ? "0" : amount.toPlainString(), r.getLong("embeddings"),
                r.getLong("embedding_tokens"), r.getLong("embedding_missing"));
    }

    public static List<String> alerts(Usage usage) {
        var flags = new ArrayList<String>();
        if (usage.blocked > 0) flags.add("BLOCKED");
        if (usage.errors > 0) flags.add("MODEL_ERROR");
        if (usage.missing > 0 || usage.embeddingMissing > 0) flags.add("MISSING_USAGE");
        return flags;
    }
}
