package io.github.liqihua.groundedrun.retrieval;

import io.github.liqihua.groundedrun.access.LibraryScope;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Uses the document embedding model but never writes an experience into a document index. */
@Component
public class ExperienceVectors {
    private final MilvusIndex milvus;
    private final NamedParameterJdbcTemplate sql;
    private final LocalEmbeddings model;

    ExperienceVectors(MilvusIndex documents, NamedParameterJdbcTemplate sql, LocalEmbeddings model) {
        this.milvus = documents.experiences();
        this.sql = sql;
        this.model = model;
    }

    public void put(String backend, UUID id, String text, LibraryScope scope) {
        float[] vector = model.passage(text, scope, id, "EMBEDDING.experience");
        if (backend.equals("milvus")) {
            milvus.putExperience(id, vector);
        } else {
            sql.update("""
                    INSERT INTO groundedrun.experience_vector(vector_id,embedding)
                    VALUES (:id,CAST(:vector AS public.vector))
                    ON CONFLICT(vector_id) DO UPDATE SET embedding=excluded.embedding
                    """, Map.of("id", id, "vector", Arrays.toString(vector)));
        }
    }

    public void clear(String backend, UUID id) {
        // pgvector rows cascade on removal of the queue entry.
        if (backend.equals("milvus")) milvus.clear(id);
    }

    public List<ScoredChunk> search(String backend, String question, List<UUID> allowed, int limit, LibraryScope scope, UUID run) {
        if (allowed.isEmpty()) return List.of();
        var vector = model.query(question, scope, run, "EMBEDDING.recall");
        var ranked = new ArrayList<ScoredChunk>();
        for (int i = 0; i < allowed.size(); i += 500) {
            var ids = allowed.subList(i, Math.min(i + 500, allowed.size()));
            if (backend.equals("milvus")) {
                ranked.addAll(milvus.search(vector, ids, limit));
            } else {
                ranked.addAll(sql.query("""
                        SELECT vector_id,1-(embedding <=> CAST(:vector AS public.vector)) AS score
                        FROM groundedrun.experience_vector WHERE vector_id IN (:ids)
                        ORDER BY score DESC,vector_id LIMIT :limit
                        """, Map.of("vector", Arrays.toString(vector), "ids", ids, "limit", limit),
                        (rs, n) -> new ScoredChunk(rs.getObject(1, UUID.class), rs.getDouble(2))));
            }
        }
        return ranked.stream().sorted(Comparator.comparingDouble(ScoredChunk::score).reversed()
                .thenComparing(ScoredChunk::id)).limit(limit).toList();
    }
}
