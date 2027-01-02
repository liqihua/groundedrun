package io.github.liqihua.groundedrun.agent;

import java.util.UUID;
import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.retrieval.LocalEmbeddings;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;

import static io.github.liqihua.groundedrun.agent.AgentTool.*;

/** Only narrow an otherwise unclassified, short request when two intent scores are well separated. */
@Component
class IntentMatcher {
    private record Example(AgentTool tool, String text) {}
    private static final List<Example> EXAMPLES = List.of(
            new Example(DOCUMENTS, "给我一份近期上传的文件目录"),
            new Example(DOCUMENTS, "库里有哪些资料，展示文件名称"),
            new Example(SEARCH, "从资料里摘录和问题相关的条款"),
            new Example(SEARCH, "在知识库里查一查具体标准是多少"),
            new Example(SYNC, "外部来源的数据最近拉取成功了没有"),
            new Example(SYNC, "同步有没有报错"),
            new Example(STATUS, "文档没有生效，检查处理进度"),
            new Example(VERSIONS, "查看一份文件的历次修订记录"));

    private final LocalEmbeddings model;
    private List<float[]> vectors;

    IntentMatcher(LocalEmbeddings model) {
        this.model = model;
    }

    AgentTool match(String text, LibraryScope scope, UUID id) {
        try {
            var examples = examples();
            var question = scope == null ? model.passage(text) : model.passage(text, scope, id, "EMBEDDING.intent");
            var scores = new EnumMap<AgentTool, Double>(AgentTool.class);
            for (int i = 0; i < examples.size(); i++) {
                scores.merge(EXAMPLES.get(i).tool(), cosine(examples.get(i), question), Math::max);
            }
            var ranked = new ArrayList<>(scores.keySet());
            ranked.sort((a, b) -> Double.compare(scores.get(b), scores.get(a)));
            double top = scores.get(ranked.getFirst());
            return top >= 0.75 && top - scores.get(ranked.get(1)) >= 0.05 ? ranked.getFirst() : null;
        } catch (RuntimeException unavailable) {
            // Semantic routing is optional. A missing embedding runtime must not disable metadata tools.
            return null;
        }
    }

    private synchronized List<float[]> examples() {
        if (vectors == null) vectors = EXAMPLES.stream().map(e -> model.passage(e.text())).toList();
        return vectors;
    }

    private static double cosine(float[] a, float[] b) {
        double aa = 0, bb = 0, ab = 0;
        for (int i = 0; i < a.length; i++) {
            aa += a[i] * a[i];
            bb += b[i] * b[i];
            ab += a[i] * b[i];
        }
        return aa == 0 || bb == 0 ? 0 : ab / Math.sqrt(aa * bb);
    }
}
