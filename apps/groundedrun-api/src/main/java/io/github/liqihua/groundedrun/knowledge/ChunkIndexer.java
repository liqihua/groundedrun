package io.github.liqihua.groundedrun.knowledge;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import io.github.liqihua.groundedrun.retrieval.LocalEmbeddings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class ChunkIndexer {
    private static final Logger log = LoggerFactory.getLogger(ChunkIndexer.class);
    private static final int BATCH_SIZE = 16;
    private record Job(UUID id, String storageKey) {}

    private final JdbcTemplate db;
    private final LocalEmbeddings model;
    private final OriginalStore originals;

    ChunkIndexer(JdbcTemplate db, LocalEmbeddings model, OriginalStore originals) {
        this.db = db;
        this.model = model;
        this.originals = originals;
    }

    // One bounded transaction per batch. A restart releases the lock and resumes from committed chunks.
    @Scheduled(fixedDelay = 1000)
    @Transactional
    public void processBatch() {
        List<Job> jobs = db.query("""
            SELECT v.id, v.storage_key FROM groundedrun.document_version v
            WHERE v.index_state = 'pending' AND NOT EXISTS (
                SELECT 1 FROM groundedrun.document_version newer
                WHERE newer.document_id = v.document_id AND newer.number > v.number)
            ORDER BY v.created_at, v.id LIMIT 1 FOR UPDATE OF v SKIP LOCKED
            """, DataClassRowMapper.newInstance(Job.class));
        if (jobs.isEmpty()) return;
        Job job = jobs.getFirst();
        List<TextSplitter.Chunk> chunks = db.query("""
            SELECT c.id, c.heading, c.start_offset, c.end_offset FROM groundedrun.chunk c
            WHERE c.version_id = ? AND NOT EXISTS (
                SELECT 1 FROM groundedrun.indexed_chunk i WHERE i.chunk_id = c.id)
            ORDER BY c.ordinal LIMIT ?
            """, DataClassRowMapper.newInstance(TextSplitter.Chunk.class), job.id(), BATCH_SIZE);
        try {
            if (!chunks.isEmpty()) {
                String original = new String(originals.read(job.storageKey()), StandardCharsets.UTF_8);
                for (var chunk : chunks) {
                    index(chunk, original.substring(chunk.startOffset(), chunk.endOffset()));
                }
            }
            if (chunks.size() < BATCH_SIZE) {
                db.update("UPDATE groundedrun.document_version SET index_state = 'ready' WHERE id = ?", job.id());
            }
        } catch (DataAccessException e) {
            throw e; // Roll back; the scheduler can retry a database failure.
        } catch (RuntimeException e) {
            log.error("Could not index document version {}", job.id(), e);
            db.update("UPDATE groundedrun.document_version SET index_state = 'failed' WHERE id = ?", job.id());
        }
    }

    private void index(TextSplitter.Chunk chunk, String body) {
        String input = chunk.heading().isBlank() ? body : chunk.heading() + "\n" + body;
        String key = KnowledgeService.digest((LocalEmbeddings.REVISION + "\0" + input).getBytes(StandardCharsets.UTF_8));
        boolean cached = Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS (SELECT 1 FROM groundedrun.embedding_cache WHERE cache_key = ?)
            """, Boolean.class, key));
        if (!cached) {
            db.update("""
                INSERT INTO groundedrun.embedding_cache(cache_key, embedding) VALUES (?, CAST(? AS public.vector))
                ON CONFLICT (cache_key) DO NOTHING
                """, key, model.passage(input));
        }
        db.update("INSERT INTO groundedrun.indexed_chunk(chunk_id, cache_key, body) VALUES (?, ?, ?)",
            chunk.id(), key, body);
    }
}
