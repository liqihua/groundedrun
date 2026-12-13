package io.github.liqihua.groundedrun.retrieval;

import io.github.liqihua.groundedrun.access.LibraryAccess;
import io.github.liqihua.groundedrun.access.LibraryScope;

import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
class KnowledgeRetriever implements DocumentRetriever {
    private final JdbcTemplate db;
    private final LocalEmbeddings model;
    private final LibraryAccess access;
    private final ObjectMapper json;
    private final IndexCatalog catalog;

    KnowledgeRetriever(
            JdbcTemplate db,
            LocalEmbeddings model,
            IndexCatalog catalog,
            LibraryAccess access,
            ObjectMapper json) {
        this.json = json;
        this.access = access;
        this.db = db;
        this.model = model;
        this.catalog = catalog;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Document> retrieve(Query query) {
        if (!(query.context().get("libraryScope") instanceof LibraryScope principal))
            throw new IllegalStateException("缺少知识库访问范围");
        access.require(principal, LibraryAccess.Role.READER);
        String active = catalog.active();
        var versions =
                db.queryForList(
                        """
                        SELECT DISTINCT ON (v.document_id) v.id FROM groundedrun.document_version v
                        JOIN groundedrun.version_index j ON j.version_id=v.id AND j.backend=? AND j.state='ready'
                        JOIN groundedrun.readable_document d ON d.id=v.document_id
                        WHERE d.library_id=? AND d.withdrawn_at IS NULL
                        ORDER BY v.document_id,v.number DESC
                        """,
                        UUID.class,
                        active,
                        principal.library());
        if (versions.isEmpty()) return List.of();
        var vector = model.query(query.text());
        var candidates = new ArrayList<VectorIndex.Hit>();
        for (int start = 0; start < versions.size(); start += 256) {
            var scope = versions.subList(start, Math.min(start + 256, versions.size()));
            candidates.addAll(catalog.index(active).search(vector, scope, 5));
        }
        var best =
                candidates.stream()
                        .sorted(
                                Comparator.comparingDouble(VectorIndex.Hit::score)
                                        .reversed()
                                        .thenComparing(VectorIndex.Hit::id))
                        .limit(5)
                        .toList();
        if (best.isEmpty()) return List.of();
        var named = new NamedParameterJdbcTemplate(db);
        var documents =
                named.query(
                        """
                        SELECT c.id,c.body,c.heading,c.ordinal,c.location,v.id AS version_id,v.number,d.id AS document_id,d.name
                        FROM groundedrun.chunk c JOIN groundedrun.document_version v ON v.id=c.version_id
                        JOIN groundedrun.readable_document d ON d.id=v.document_id WHERE c.id IN (:ids)
                        """,
                        Map.of("ids", best.stream().map(VectorIndex.Hit::id).toList()),
                        (rs, i) ->
                                Document.builder()
                                        .id(rs.getString("id"))
                                        .text(rs.getString("body"))
                                        .metadata(
                                                Map.of(
                                                        "documentId",
                                                        rs.getString("document_id"),
                                                        "documentName",
                                                        rs.getString("name"),
                                                        "versionId",
                                                        rs.getString("version_id"),
                                                        "versionNumber",
                                                        rs.getInt("number"),
                                                        "ordinal",
                                                        rs.getInt("ordinal"),
                                                        "heading",
                                                        rs.getString("heading"),
                                                        "location",
                                                        json.readValue(
                                                                rs.getString("location"),
                                                                new TypeReference<
                                                                        Map<String, Object>>() {})))
                                        .build());
        var ordered = new ArrayList<Document>();
        for (var hit : best) {
            documents.stream()
                    .filter(d -> d.getId().equals(hit.id().toString()))
                    .findFirst()
                    .ifPresent(d -> ordered.add(d.mutate().score(hit.score()).build()));
        }
        return ordered;
    }
}
