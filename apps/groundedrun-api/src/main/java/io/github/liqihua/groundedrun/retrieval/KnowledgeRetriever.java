package io.github.liqihua.groundedrun.retrieval;

import io.github.liqihua.groundedrun.access.LibraryAccess;
import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.retrieval.SearchResult.*;

import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Component
public class KnowledgeRetriever implements DocumentRetriever {
    private static final int CANDIDATES = 20;
    private static final int RESULTS = 5;
    private final LocalReranker reranker;
    private final TransactionTemplate snapshot;
    private final Bm25Index bm25;
    private final JdbcTemplate db;
    private final LocalEmbeddings model;
    private final LibraryAccess access;
    private final ObjectMapper json;
    private final IndexCatalog catalog;

    KnowledgeRetriever(
            JdbcTemplate db,
            PlatformTransactionManager transactions,
            LocalReranker reranker,
            Bm25Index bm25,
            LocalEmbeddings model,
            IndexCatalog catalog,
            LibraryAccess access,
            ObjectMapper json) {
        this.reranker = reranker;
        snapshot = new TransactionTemplate(transactions);
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.bm25 = bm25;
        this.json = json;
        this.access = access;
        this.db = db;
        this.model = model;
        this.catalog = catalog;
    }

    @Override
    public List<Document> retrieve(Query query) {
        return search(query, Mode.HYBRID).matches().stream().map(Match::document).toList();
    }

    static double millis(long start) {
        return Math.round((System.nanoTime() - start) / 10_000.0) / 100.0;
    }

    public SearchResult search(Query query, Mode mode) {
        long started = System.nanoTime();
        // Release the SQL snapshot and its connection before CPU inference. Only authorized,
        // published passages can reach the local model.
        var pool = snapshot.execute(status -> candidates(query, mode));
        List<Match> matches = pool.matches();
        RerankTrace rerank = null;
        if (mode == Mode.RERANK) {
            int window = Math.min(matches.size(), LocalReranker.WINDOW);
            var outcome = reranker.apply(query.text(), matches.subList(0, window));
            var ranked = new ArrayList<>(outcome.matches());
            ranked.addAll(matches.subList(window, matches.size()));
            matches = ranked;
            rerank = outcome.trace();
        }
        var audit = new ArrayList<Candidate>();
        for (var match : matches.stream().limit(CANDIDATES).toList()) {
            var ranking = match.ranking();
            String key = match.document().getId();
            int pos = ranking.rrfRank() == null ? ranking.rank() : ranking.rrfRank();
            var origins = List.of(new Position("primary", ranking.vectorRank(), ranking.bm25Rank(), pos));
            String state = ranking.rank() <= RESULTS ? "returned" :
                    rerank != null && ranking.rerankScore() != null ? "rerank_cut" : "rank_cut";
            audit.add(new Candidate(key, ranking.rank(), pos, origins, ranking.rerankScore(), state));
        }
        var primary = new Route("primary", query.text(), pool.vectorCount(), pool.bm25Count());
        var trace =
                new Trace(
                        mode,
                        pool.backend(),
                        pool.vectorCount(),
                        pool.bm25Count(),
                        pool.embeddingMs(),
                        pool.vectorMs(),
                        pool.bm25Ms(),
                        pool.fusionMs(),
                        rerank,
                        millis(started), new Recall("single", List.of(primary), matches.size(), audit));
        return new SearchResult(matches.stream().limit(RESULTS).toList(), trace);
    }

    private record Pool(
            List<Match> matches,
            String backend,
            int vectorCount,
            int bm25Count,
            Double embeddingMs,
            Double vectorMs,
            Double bm25Ms,
            Double fusionMs) {}

    private Pool candidates(Query query, Mode mode) {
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
        List<ScoredChunk> vector = List.of(), keyword = List.of();
        Set<String> codes = Set.of();
        Double embeddingMs = null, vectorMs = null, bm25Ms = null, fusionMs = null;
        if (mode != Mode.BM25 && !versions.isEmpty()) {
            long t = System.nanoTime();
            var embedding = model.query(query.text());
            embeddingMs = millis(t);
            t = System.nanoTime();
            vector = vectorSearch(embedding, versions, active);
            vectorMs = millis(t);
        }
        if (mode != Mode.VECTOR && !versions.isEmpty()) {
            long t = System.nanoTime();
            codes = BusinessCodes.codes(query.text());
            keyword = bm25.search(principal.library(), versions, query.text(), codes, CANDIDATES);
            bm25Ms = millis(t);
        }
        long t = System.nanoTime();
        var ordered = RankFusion.order(vector, keyword, mode);
        if (mode.fused()) fusionMs = millis(t);
        var matches = hydrate(principal.library(), versions, ordered, mode, codes);
        return new Pool(matches, active, vector.size(), keyword.size(), embeddingMs, vectorMs, bm25Ms, fusionMs);
    }

    private List<ScoredChunk> vectorSearch(float[] vector, List<UUID> versions, String active) {
        var candidates = new ArrayList<ScoredChunk>();
        for (int start = 0; start < versions.size(); start += 256) {
            var scope = versions.subList(start, Math.min(start + 256, versions.size()));
            candidates.addAll(catalog.index(active).search(vector, scope, CANDIDATES));
        }
        return candidates.stream()
                .sorted(
                        Comparator.comparingDouble(ScoredChunk::score)
                                .reversed()
                                .thenComparing(ScoredChunk::id))
                .limit(CANDIDATES)
                .toList();
    }

    private List<Match> hydrate(
            UUID library,
            List<UUID> versions,
            List<RankFusion.Candidate> ordered,
            Mode mode,
            Set<String> codes) {
        if (ordered.isEmpty()) return List.of();
        var named = new NamedParameterJdbcTemplate(db);
        var documents =
                named.query(
                        """
                        SELECT c.id,c.body,c.heading,c.ordinal,c.location,v.id AS version_id,v.number,d.id AS document_id,d.name
                        FROM groundedrun.chunk c JOIN groundedrun.document_version v ON v.id=c.version_id
                        JOIN groundedrun.readable_document d ON d.id=v.document_id WHERE c.id IN (:ids)
                            AND d.library_id=:library AND d.withdrawn_at IS NULL
                        """,
                        Map.of(
                                "ids",
                                ordered.stream().map(RankFusion.Candidate::id).toList(),
                                "library",
                                library),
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
        var published = Set.copyOf(versions);
        var allowed = new HashMap<String, Document>();
        for (Document doc : documents) {
            var metadata = doc.getMetadata();
            if (!published.contains(UUID.fromString((String) metadata.get("versionId")))) continue;
            // A vector neighbour with a different business identifier is not evidence for this ID.
            if (!codes.isEmpty()
                    && Collections.disjoint(
                            codes, BusinessCodes.codes(metadata.get("heading") + "\n" + doc.getText())))
                continue;
            allowed.put(doc.getId(), doc);
        }
        var matches = new ArrayList<Match>();
        for (var hit : ordered) {
            var doc = allowed.get(hit.id().toString());
            if (doc == null) continue;
            var ranking = hit.ranking(matches.size() + 1, mode);
            matches.add(new Match(doc.mutate().score(ranking.score()).build(), ranking));
        }
        return matches;
    }
}
