package io.github.liqihua.groundedrun.retrieval;

import java.util.List;
import java.util.Map;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class KnowledgeRetriever implements DocumentRetriever {
    private final JdbcTemplate db;
    private final LocalEmbeddings model;

    KnowledgeRetriever(JdbcTemplate db, LocalEmbeddings model) {
        this.db = db;
        this.model = model;
    }

    @Override
    public List<Document> retrieve(Query query) {
        String vector = model.query(query.text());
        return db.query("""
            SELECT c.id, c.heading, i.body, c.ordinal, d.id AS document_id, d.name, v.id AS version_id, v.number,
                   1 - (e.embedding <=> CAST(? AS public.vector)) AS score
            FROM groundedrun.document d
            JOIN LATERAL (
                SELECT id, number FROM groundedrun.document_version
                WHERE document_id = d.id AND index_state = 'ready' ORDER BY number DESC LIMIT 1
            ) v ON true
            JOIN groundedrun.chunk c ON c.version_id = v.id
            JOIN groundedrun.indexed_chunk i ON i.chunk_id = c.id
            JOIN groundedrun.embedding_cache e ON e.cache_key = i.cache_key
            ORDER BY score DESC, d.id, c.ordinal LIMIT 5
            """, (rs, row) -> Document.builder()
                .id(rs.getString("id"))
                .text(rs.getString("body"))
                .score(rs.getDouble("score"))
                .metadata(Map.of("documentId", rs.getString("document_id"), "documentName", rs.getString("name"),
                        "versionId", rs.getString("version_id"), "versionNumber", rs.getInt("number"),
                        "heading", rs.getString("heading"), "ordinal", rs.getInt("ordinal")))
                .build(), vector);
    }
}
