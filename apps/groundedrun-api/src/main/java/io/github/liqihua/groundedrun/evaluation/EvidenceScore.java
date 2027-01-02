package io.github.liqihua.groundedrun.evaluation;

import io.github.liqihua.groundedrun.chat.EvaluationChat;

import java.util.*;

/** A target is a required chunk of a specific document revision. Do not retain unrelated candidate IDs. */
record EvidenceScore(List<Target> targets, Double ndcg10) {
    record Target(UUID id, Integer rank, boolean reviewed, boolean accepted, boolean cited) {}

    static EvidenceScore of(Examples.Example example, EvaluationChat.Outcome run) {
        var required = example.expectedChunkIds();
        if (required.isEmpty()) return new EvidenceScore(List.of(), null);
        var best = new HashMap<String,Integer>();
        double ideal = 0, gain = 0;
        for (int i=0; i<Math.min(10,required.size()); i++) ideal += 1/Math.log(i+2);
        var ids = new HashSet<String>();
        required.forEach(id -> ids.add(id.toString()));
        for (var ranking : run.candidates()) {
            var seen = new HashSet<String>();
            double score = 0;
            for (int i=0; i<Math.min(20,ranking.size()); i++) {
                String id = ranking.get(i);
                if (!ids.contains(id) || !seen.add(id)) continue;
                best.merge(id,i+1,Math::min);
                if (i<10) score += 1/Math.log(i+2);
            }
            gain = Math.max(gain,score);
        }
        return new EvidenceScore(required.stream().map(id -> {
            String key = id.toString();
            return new Target(id,best.get(key),run.signals().reviewed().contains(key),
                    run.signals().accepted().contains(key),run.citations().contains(key));
        }).toList(),gain/ideal);
    }

    double recall(int k) {
        return targets.stream().filter(t -> t.rank != null && t.rank <= k).count() / (double) targets.size();
    }
}
