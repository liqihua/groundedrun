package io.github.liqihua.groundedrun.agent;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Limits apply to one diagnosis. A zero token limit disables only that dimension. */
@Component
record AgentLimits(@Value("${groundedrun.agent.max-model-calls:7}") int calls,
                   @Value("${groundedrun.agent.max-input-tokens:16000}") int input,
                   @Value("${groundedrun.agent.max-total-tokens:20000}") int total,
                   @Value("${groundedrun.agent.timeout-ms:90000}") int timeoutMs,
                   @Value("${groundedrun.agent.compact-enabled:true}") boolean compact) {
    AgentLimits {
        if (calls < 0 || calls > ToolRuntime.MAX_CALLS + 1 || input < 0 || total < 0
                || timeoutMs < 1 || timeoutMs > 120000)
            throw new IllegalArgumentException("请核对 Agent 调用次数、Token 限额和任务超时时间");
    }
}
