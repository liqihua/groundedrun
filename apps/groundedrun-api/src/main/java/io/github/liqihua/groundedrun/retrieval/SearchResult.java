package io.github.liqihua.groundedrun.retrieval;

import com.fasterxml.jackson.annotation.JsonValue;

import org.springframework.ai.document.Document;

import java.util.List;
import java.util.Locale;

public record SearchResult(List<Match> matches, Trace trace) {
    public enum Mode {
        VECTOR,
        BM25,
        HYBRID,
        RERANK;

        boolean fused() {
            return this == HYBRID || this == RERANK;
        }

        @JsonValue
        public String value() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public record RerankTrace(String status, String model, int candidates, double ms) {}

    public record Trace(
            Mode mode,
            String backend,
            int vectorCount,
            int bm25Count,
            Double embeddingMs,
            Double vectorMs,
            Double bm25Ms,
            Double fusionMs,
            RerankTrace rerank,
            double totalMs) {}

    public record Ranking(
            int rank,
            Mode mode,
            Integer vectorRank,
            Double vectorScore,
            Integer bm25Rank,
            Double bm25Score,
            Double rrfScore,
            Integer rrfRank,
            Double rerankScore) {
        Ranking reranked(int position, double logit) {
            return new Ranking(
                    position,
                    mode,
                    vectorRank,
                    vectorScore,
                    bm25Rank,
                    bm25Score,
                    rrfScore,
                    rrfRank,
                    logit);
        }

        public double score() {
            return switch (mode) {
                case VECTOR -> vectorScore;
                case BM25 -> bm25Score;
                case HYBRID -> rrfScore;
                case RERANK -> rerankScore == null ? rrfScore : rerankScore;
            };
        }
    }

    public record Match(Document document, Ranking ranking) {}
}
