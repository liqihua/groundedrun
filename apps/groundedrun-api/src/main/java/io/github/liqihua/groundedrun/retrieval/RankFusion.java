package io.github.liqihua.groundedrun.retrieval;

import io.github.liqihua.groundedrun.retrieval.SearchResult.Mode;
import io.github.liqihua.groundedrun.retrieval.SearchResult.Ranking;

import java.util.*;

final class RankFusion {
    private static final int K = 60;

    private record Position(int rank, double score) {}

    record Candidate(UUID id, Position vector, Position keyword) {
        private static double reciprocal(Position p) {
            return p == null ? 0 : 1.0 / (K + p.rank());
        }

        double rrf() {
            return reciprocal(vector) + reciprocal(keyword);
        }

        Ranking ranking(int rank, Mode mode) {
            return new Ranking(
                    rank,
                    mode,
                    vector == null ? null : vector.rank(),
                    vector == null ? null : vector.score(),
                    keyword == null ? null : keyword.rank(),
                    keyword == null ? null : keyword.score(),
                    mode.fused() ? rrf() : null,
                    mode.fused() ? rank : null,
                    null);
        }
    }

    private static Map<UUID, Position> positions(List<ScoredChunk> hits) {
        var result = new LinkedHashMap<UUID, Position>();
        for (var hit : hits)
            result.putIfAbsent(hit.id(), new Position(result.size() + 1, hit.score()));
        return result;
    }

    static List<Candidate> order(List<ScoredChunk> vector, List<ScoredChunk> keyword, Mode mode) {
        var v = positions(vector);
        var b = positions(keyword);
        var ids = new LinkedHashSet<>(v.keySet());
        ids.addAll(b.keySet());
        var result = new ArrayList<Candidate>();
        for (var id : ids) result.add(new Candidate(id, v.get(id), b.get(id)));
        // Stable tie break: original vector order, then original keyword order.
        if (mode.fused()) result.sort(Comparator.comparingDouble(Candidate::rrf).reversed());
        return result;
    }
}
