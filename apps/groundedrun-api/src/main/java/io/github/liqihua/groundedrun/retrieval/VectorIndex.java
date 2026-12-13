package io.github.liqihua.groundedrun.retrieval;

import java.util.List;
import java.util.UUID;

public interface VectorIndex {
    record Passage(UUID id, String body, String input, String cacheKey) {}

    String backend();

    void write(UUID version, List<Passage> chunks);

    List<ScoredChunk> search(float[] vector, List<UUID> versions, int limit);

    long count(UUID version);

    void clear(UUID version);
}
