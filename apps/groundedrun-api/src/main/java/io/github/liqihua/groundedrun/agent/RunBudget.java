package io.github.liqihua.groundedrun.agent;

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Meter completed calls at provider boundaries. Never treat missing usage as zero. */
final class RunBudget {
    private final AgentLimits limits;
    private final LongSupplier clock;
    private final long deadline;
    private int allowed;
    private int started;
    private long input;
    private long total;
    private volatile String reason;

    RunBudget(AgentLimits limits, LongSupplier clock) {
        this.limits = limits;
        this.clock = clock;
        this.allowed = limits.calls();
        deadline = clock.getAsLong() + TimeUnit.MILLISECONDS.toNanos(limits.timeoutMs());
    }

    // A request or route may only lower the operator's ceiling. Never reset an in-flight counter.
    synchronized void restrict(int calls) {
        if (calls < 0 || started != 0) throw new IllegalArgumentException("无效的模型预算");
        allowed = Math.min(allowed, calls);
    }

    synchronized int allowed() {
        return allowed;
    }

    synchronized void beforeModel() {
        remainingMs();
        if (started >= allowed) throw exhaust("model_calls");
        if (limits.input() > 0 && input >= limits.input()) throw exhaust("input_tokens");
        if (limits.total() > 0 && total >= limits.total()) throw exhaust("total_tokens");
        started++;
    }

    synchronized void completed(Integer prompt, Integer output) {
        remainingMs();
        if (prompt == null || output == null || prompt <= 0 || output <= 0) {
            if (limits.input() > 0 || limits.total() > 0) throw exhaust("missing_usage");
            return;
        }
        input += prompt;
        total += (long) prompt + output;
        if (limits.input() > 0 && input > limits.input()) throw exhaust("input_tokens");
        if (limits.total() > 0 && total > limits.total()) throw exhaust("total_tokens");
    }

    int remainingMs() {
        if (reason != null) throw new Exhausted();
        long left = deadline - clock.getAsLong();
        if (left <= 0) throw exhaust("timeout");
        return (int) Math.ceilDiv(left, TimeUnit.MILLISECONDS.toNanos(1));
    }

    String reason() {
        return reason;
    }

    synchronized Exhausted exhaust(String code) {
        if (reason == null) reason = code;
        return new Exhausted();
    }

    static final class Exhausted extends RuntimeException {}
}
