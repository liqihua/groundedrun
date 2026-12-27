package io.github.liqihua.groundedrun.agent;

import io.github.liqihua.groundedrun.agent.KnowledgeTools.FileInfo;
import io.github.liqihua.groundedrun.agent.KnowledgeTools.Status;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.HashSet;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.*;

class AgentToolTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void uniqueSchemasRejectScopeOverridesAndUnexpectedTypes() {
        var names = new HashSet<String>();
        for (var tool : AgentTool.values()) {
            assertTrue(names.add(tool.id));
            assertEquals(tool, AgentTool.named(tool.id).orElseThrow());
            var schema = json.valueToTree(tool.schema());
            assertFalse(schema.path("additionalProperties").asBoolean());
            String key = schema.path("required").get(0).asString();
            int max = schema.path("properties").path(key).path("maxLength").asInt();
            assertEquals("test", tool.validate(json.valueToTree(Map.of(key, " test "))));
            assertNull(tool.validate(json.valueToTree(Map.of(key, "a", "libraryId", UUID.randomUUID()))));
            assertNull(tool.validate(json.valueToTree(Map.of(key, 1))));
            assertNull(tool.validate(json.valueToTree(Map.of(key, "x".repeat(max + 1)))));
        }
        assertTrue(AgentTool.named("withdraw").isEmpty());
    }

    @Test
    void timeoutInterruptsTheWorkerAndPropagatesRealFailures() throws Exception {
        var stopped = new CountDownLatch(1);
        assertThrows(TimeoutException.class, () -> ToolRuntime.timed(() -> {
            try {
                Thread.sleep(10_000);
                return "late result";
            } finally {
                stopped.countDown();
            }
        }, 200));
        assertTrue(stopped.await(2, TimeUnit.SECONDS));
        var failure = new IllegalArgumentException();
        assertSame(failure, assertThrows(IllegalArgumentException.class,
                () -> ToolRuntime.timed(() -> { throw failure; }, 1000)));
    }

    @Test
    void distinguishParseAndIndexFailureFromPublication() {
        var file = new FileInfo(UUID.randomUUID(), "制度", "upload", null, false);
        var broken = KnowledgeTools.diagnose(new Status(file, 2, 1, "ready", "failed", 1, 3));
        assertTrue(broken.contains("索引失败"));
        assertTrue(broken.contains("当前可检索版本为 V1"));
        var pending = KnowledgeTools.diagnose(new Status(file, 1, null, "pending", "pending", 0, 0));
        assertTrue(pending.contains("等待解析"));
        assertTrue(pending.contains("没有可检索版本"));
        var parsing = KnowledgeTools.diagnose(new Status(file, 1, null, "failed", "pending", 0, 0));
        assertTrue(parsing.contains("解析失败"));
        assertFalse(parsing.contains("等待索引"));
    }
}
