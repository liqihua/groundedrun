package io.github.liqihua.groundedrun.retrieval;

import dev.langchain4j.model.embedding.onnx.bgesmallzhv15q.BgeSmallZhV15QuantizedEmbeddingModel;
import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.models.ModelUsage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

@Component
public class LocalEmbeddings {
    public static final String REVISION = "bge-small-zh-v1.5-q/1.24.1-beta34/heading-v1";
    private final ModelUsage usage;

    @Autowired
    LocalEmbeddings(ModelUsage usage) { this.usage = usage; }

    protected LocalEmbeddings() { this(null); }

    // Loading the native runtime should not be required for uploads or viewing originals.
    private static class RuntimeModel {
        private static final BgeSmallZhV15QuantizedEmbeddingModel INSTANCE = new BgeSmallZhV15QuantizedEmbeddingModel();
    }

    // Shared routing examples are initialization work, not a workspace request.
    public float[] passage(String text) {
        return passage(text, null, null, null);
    }

    public float[] passage(String text, LibraryScope scope, UUID runId, String purpose) {
        return passage(text, scope, runId, purpose, null);
    }

    private float[] passage(String text, LibraryScope scope, UUID runId, String purpose, String parentKey) {
        var started = OffsetDateTime.now(ZoneOffset.UTC);
        long since = System.nanoTime();
        Integer input = null;
        String status = "FAILED";
        try {
            var result = RuntimeModel.INSTANCE.embed(text);
            if (result.tokenUsage() != null) input = result.tokenUsage().inputTokenCount();
            status = "COMPLETED";
            return result.content().vector();
        } catch (LinkageError e) {
            throw new IllegalStateException("本地 Embedding 运行时加载失败", e);
        } finally {
            if (scope != null) usage.embedding(scope, runId, purpose, REVISION, input, status,
                    parentKey, started, (System.nanoTime() - since) / 1_000_000d);
        }
    }

    float[] query(String question, LibraryScope scope, UUID run, String purpose) {
        return query(question, scope, run, purpose, null);
    }

    float[] query(String question, LibraryScope scope, UUID run, String purpose, String parentKey) {
        return passage("为这个句子生成表示以用于检索相关文章：" + question, scope, run, purpose, parentKey);
    }
}
