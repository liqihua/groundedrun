package io.github.liqihua.groundedrun.retrieval;

import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import ai.djl.util.PairList;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import io.github.liqihua.groundedrun.retrieval.SearchResult.Match;
import io.github.liqihua.groundedrun.retrieval.SearchResult.RerankTrace;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/** A single local CPU session. If it cannot serve this request, keep the complete RRF order. */
@Component
final class LocalReranker {
    static final int WINDOW = 12;
    private static final Logger log = LoggerFactory.getLogger(LocalReranker.class);
    private static final String MODEL = "mmarco-mMiniLMv2-L12-H384-v1@1427fd65-int8";
    private final Path weights;
    private final Path vocabulary;
    private final ReentrantLock lock = new ReentrantLock();
    private Inference inference;

    LocalReranker(@Value("${groundedrun.reranker-dir}") Path directory) {
        weights = directory.resolve("model_qint8_arm64.onnx");
        vocabulary = directory.resolve("tokenizer.json");
    }

    record Outcome(List<Match> matches, RerankTrace trace) {}

    private Outcome result(List<Match> matches, String status, long start) {
        return new Outcome(
                matches,
                new RerankTrace(status, MODEL, matches.size(), KnowledgeRetriever.millis(start)));
    }

    Outcome apply(String question, List<Match> matches) {
        long start = System.nanoTime();
        if (matches.isEmpty()) return result(matches, "empty", start);
        if (!lock.tryLock()) return result(matches, "busy", start);
        try {
            if (inference == null) {
                if (!Files.isRegularFile(weights) || !Files.isRegularFile(vocabulary))
                    return result(matches, "missing", start);
                inference = new Inference(weights, vocabulary);
            }
            var scores = inference.score(question, matches);
            var indices = new ArrayList<Integer>();
            for (int i = 0; i < matches.size(); i++) {
                if (!Float.isFinite(scores[i][0]))
                    throw new IllegalStateException("Invalid reranker score");
                indices.add(i);
            }
            // List.sort is stable, so tied logits keep the original RRF ranking.
            indices.sort(Comparator.comparingDouble((Integer i) -> scores[i][0]).reversed());
            var ordered = new ArrayList<Match>();
            for (int i : indices) {
                var match = matches.get(i);
                var ranking = match.ranking().reranked(ordered.size() + 1, scores[i][0]);
                ordered.add(
                        new Match(
                                match.document().mutate().score(ranking.score()).build(), ranking));
            }
            return result(ordered, "applied", start);
        } catch (IOException | OrtException | RuntimeException | LinkageError e) {
            log.warn(
                    "Local reranking failed ({}), retaining RRF order",
                    e.getClass().getSimpleName());
            return result(matches, "failed", start);
        } finally {
            lock.unlock();
        }
    }

    @PreDestroy
    void close() throws OrtException {
        lock.lock();
        try {
            if (inference != null) inference.close();
        } finally {
            lock.unlock();
        }
    }

    // Keep native libraries lazy so the original three search modes need no model files.
    private static final class Inference implements AutoCloseable {
        private final OrtEnvironment env = OrtEnvironment.getEnvironment();
        private final OrtSession session;
        private final HuggingFaceTokenizer tokenizer;

        Inference(Path weights, Path vocabulary) throws IOException, OrtException {
            tokenizer =
                    HuggingFaceTokenizer.builder()
                            .optTokenizerPath(vocabulary)
                            .optMaxLength(512)
                            .optTruncation(true)
                            .optPadding(true)
                            .build();
            try (var options = new OrtSession.SessionOptions()) {
                options.setIntraOpNumThreads(
                        Math.min(4, Runtime.getRuntime().availableProcessors()));
                session = env.createSession(weights.toString(), options);
            } catch (OrtException | RuntimeException | LinkageError e) {
                tokenizer.close();
                throw e;
            }
        }

        float[][] score(String question, List<Match> matches) throws OrtException {
            var pairs = new PairList<String, String>();
            for (var match : matches) {
                var doc = match.document();
                var heading = (String) doc.getMetadata().get("heading");
                var body = doc.getText();
                pairs.add(
                        question,
                        heading.isBlank() || body.contains(heading) ? body : heading + "\n" + body);
            }
            var encodings = tokenizer.batchEncode(pairs);
            long[][] ids = new long[encodings.length][];
            long[][] mask = new long[encodings.length][];
            for (int i = 0; i < encodings.length; i++) {
                ids[i] = encodings[i].getIds();
                mask[i] = encodings[i].getAttentionMask();
            }
            try (var input = OnnxTensor.createTensor(env, ids);
                    var attention = OnnxTensor.createTensor(env, mask);
                    var result =
                            session.run(Map.of("input_ids", input, "attention_mask", attention))) {
                return (float[][]) result.get(0).getValue();
            }
        }

        @Override
        public void close() throws OrtException {
            try {
                session.close();
            } finally {
                tokenizer.close();
            }
        }
    }
}
