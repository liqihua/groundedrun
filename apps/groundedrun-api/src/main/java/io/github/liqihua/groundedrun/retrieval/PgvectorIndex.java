package io.github.liqihua.groundedrun.retrieval;

import io.github.liqihua.groundedrun.access.LibraryScope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
class PgvectorIndex implements VectorIndex {
    private final JdbcTemplate db;
    private final NamedParameterJdbcTemplate named;
    private final LocalEmbeddings model;

    PgvectorIndex(JdbcTemplate db, LocalEmbeddings model) {
        this.db = db;
        this.named = new NamedParameterJdbcTemplate(db);
        this.model = model;
    }

    public String backend() {
        return "pgvector";
    }

    public void write(UUID version, List<Passage> chunks, LibraryScope scope) {
        for (var chunk : chunks) {
            var cached =
                    db.queryForObject(
                            "SELECT EXISTS(SELECT 1 FROM groundedrun.embedding_cache WHERE"
                                + " cache_key=?)",
                            Boolean.class,
                            chunk.cacheKey());
            if (!Boolean.TRUE.equals(cached)) {
                db.update(
                        """
                        INSERT INTO groundedrun.embedding_cache(cache_key,embedding) VALUES (?,?::public.vector)
                        ON CONFLICT DO NOTHING
                        """,
                        chunk.cacheKey(),
                        Arrays.toString(model.passage(chunk.input(), scope, version, "EMBEDDING.document")));
            }
            db.update(
                    """
                    INSERT INTO groundedrun.indexed_chunk(chunk_id,cache_key,body) VALUES (?,?,?)
                    ON CONFLICT (chunk_id) DO NOTHING
                    """,
                    chunk.id(),
                    chunk.cacheKey(),
                    chunk.body());
        }
    }

    public List<ScoredChunk> search(float[] vector, List<UUID> versions, int limit) {
        return named.query(
                """
                SELECT i.chunk_id, 1-(e.embedding <=> CAST(:vector AS public.vector)) AS score
                FROM groundedrun.chunk c JOIN groundedrun.indexed_chunk i ON i.chunk_id=c.id
                JOIN groundedrun.embedding_cache e ON e.cache_key=i.cache_key
                WHERE c.version_id IN (:versions) ORDER BY score DESC, i.chunk_id LIMIT :limit
                """,
                Map.of("vector", Arrays.toString(vector), "versions", versions, "limit", limit),
                (rs, i) -> new ScoredChunk(rs.getObject(1, UUID.class), rs.getDouble(2)));
    }

    public long count(UUID version) {
        return db.queryForObject(
                """
                SELECT count(*) FROM groundedrun.indexed_chunk i JOIN groundedrun.chunk c ON c.id=i.chunk_id WHERE c.version_id=?
                """,
                Long.class,
                version);
    }

    public void clear(UUID version) {
        db.update(
                "DELETE FROM groundedrun.indexed_chunk i USING groundedrun.chunk c WHERE"
                    + " c.id=i.chunk_id AND c.version_id=?",
                version);
    }
}
