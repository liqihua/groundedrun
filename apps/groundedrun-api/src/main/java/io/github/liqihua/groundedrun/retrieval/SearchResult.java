package io.github.liqihua.groundedrun.retrieval;

import com.fasterxml.jackson.annotation.JsonValue;

import org.springframework.ai.document.Document;

import java.util.List;
import java.util.Locale;
import java.util.Map;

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

    // Candidate diagnostics deliberately contain no excerpt, filename or section text.
    public record Route(String kind, String query, int vectors, int keywords) {}
    public record Position(String route, Integer vectorRank, Integer bm25Rank, int fusionRank,
                           String anchorId, Integer distance) {
        Position(String route, Integer vectorRank, Integer bm25Rank, int fusionRank) {
            this(route, vectorRank, bm25Rank, fusionRank, null, null);
        }
    }
    public record Candidate(String chunkId, int rank, int fusionRank, List<Position> origins,
                            Double rerankScore, String decision) {
        Candidate decision(String reason) {
            return new Candidate(chunkId, rank, fusionRank, origins, rerankScore, reason);
        }
    }

    public record Selection(int perChannel, int window, int terms, int covered, List<Integer> reviewRanks) {}

    public record Recall(String strategy, List<Route> routes, int uniqueCount, List<Candidate> candidates,
                         Selection selection) {
        public Recall(String strategy, List<Route> routes, int uniqueCount, List<Candidate> candidates) {
            this(strategy, routes, uniqueCount, candidates, null);
        }
    }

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
            double totalMs,
            Recall recall) {
        public Trace decisions(Map<String, String> reasons) {
            if (recall == null) return this; // Runs written before 18.1
            var updated = recall.candidates().stream().map(c ->
                    c.decision(reasons.getOrDefault(c.chunkId(), c.decision()))).toList();
            return new Trace(mode, backend, vectorCount, bm25Count, embeddingMs, vectorMs, bm25Ms,
                    fusionMs, rerank, totalMs, new Recall(recall.strategy(), recall.routes(), recall.uniqueCount(), updated, recall.selection()));
        }
    }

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
