package io.github.liqihua.groundedrun.retrieval;

import com.fasterxml.jackson.annotation.JsonValue;

import org.springframework.ai.document.Document;

import java.util.List;
import java.util.Locale;

public record SearchResult(List<Match> matches, Trace trace) {
    public enum Mode {
        VECTOR,
        BM25,
        HYBRID;

        @JsonValue
        public String value() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public record Trace(
            Mode mode,
            String backend,
            int vectorCount,
            int bm25Count,
            Double vectorMs,
            Double bm25Ms,
            Double fusionMs,
            double totalMs) {}

    public record Ranking(
            int rank,
            Mode mode,
            Integer vectorRank,
            Double vectorScore,
            Integer bm25Rank,
            Double bm25Score,
            Double rrfScore) {
        public double score() {
            return switch (mode) {
                case VECTOR -> vectorScore;
                case BM25 -> bm25Score;
                case HYBRID -> rrfScore;
            };
        }
    }

    public record Match(Document document, Ranking ranking) {}
}
