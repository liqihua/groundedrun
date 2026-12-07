package io.github.liqihua.groundedrun.retrieval;

import java.util.Arrays;

import dev.langchain4j.model.embedding.onnx.bgesmallzhv15q.BgeSmallZhV15QuantizedEmbeddingModel;
import org.springframework.stereotype.Component;

@Component
public class LocalEmbeddings {
    public static final String REVISION = "bge-small-zh-v1.5-q/1.24.1-beta34/heading-v1";

    // Loading the native runtime should not be required for uploads or viewing originals.
    private static class RuntimeModel {
        private static final BgeSmallZhV15QuantizedEmbeddingModel INSTANCE = new BgeSmallZhV15QuantizedEmbeddingModel();
    }

    public String passage(String text) {
        try {
            return Arrays.toString(RuntimeModel.INSTANCE.embed(text).content().vector());
        } catch (LinkageError e) {
            throw new IllegalStateException("本地 Embedding 运行时加载失败", e);
        }
    }

    String query(String question) {
        return passage("为这个句子生成表示以用于检索相关文章：" + question);
    }
}
