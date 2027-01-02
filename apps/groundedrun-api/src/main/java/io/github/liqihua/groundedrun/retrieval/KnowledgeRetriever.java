package io.github.liqihua.groundedrun.retrieval;

import io.github.liqihua.groundedrun.access.LibraryAccess;
import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.retrieval.SearchResult.*;

import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.beans.factory.annotation.Value;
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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

@Component
public class KnowledgeRetriever implements DocumentRetriever {
    private static final int CANDIDATES = 20;
    private static final int RESULTS = 5;
    private final boolean multiQuery;
    private final boolean recovery;
    private final boolean adaptive;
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
            ObjectMapper json,
            @Value("${groundedrun.retrieval.multi-query:true}") boolean multiQuery,
            @Value("${groundedrun.retrieval.recovery:true}") boolean recovery,
            @Value("${groundedrun.retrieval.adaptive:true}") boolean adaptive) {
        this.adaptive = adaptive;
        this.recovery = adaptive && recovery;
        this.multiQuery = multiQuery;
        this.reranker = reranker;
        snapshot = new TransactionTemplate(transactions);
        // Persist local embedding usage in the same snapshot without acquiring a second connection.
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
        return search(query, mode, null);
    }

    public SearchResult search(Query query, Mode mode, EvidencePlan requested) {
        EvidencePlan plan = adaptive && mode.fused() ? requested : null;
        long started = System.nanoTime();
        // Release the SQL snapshot and its connection before CPU inference. Only authorized,
        // published passages can reach the local model.
        var pool = snapshot.execute(status -> candidates(query, mode, plan));
        var scope = (LibraryScope) query.context().get("libraryScope");
        access.require(scope, LibraryAccess.Role.READER);
        List<Match> matches = pool.result().matches();
        RerankTrace rerank = null;
        if (mode == Mode.RERANK) {
            int window = Math.min(matches.size(), LocalReranker.WINDOW);
            var outcome = reranker.apply(query.text(), matches.subList(0, window));
            var ranked = new ArrayList<>(outcome.matches());
            ranked.addAll(matches.subList(window, matches.size()));
            matches = ranked;
            rerank = outcome.trace();
        }
        Selection selection = null;
        if (plan != null) {
            var ordered = plan.order(matches);
            matches = ordered.matches();
            selection = ordered.selection();
        }
        int returned = selection == null ? RESULTS : selection.window();
        var audit = new ArrayList<Candidate>();
        for (var match : matches.stream().limit(CANDIDATES).toList()) {
            var ranking = match.ranking();
            String key = match.document().getId();
            int pos = ranking.rrfRank() == null ? ranking.rank() : ranking.rrfRank();
            var origins = pool.result().origins().get(key);
            String state = ranking.rank() <= returned ? "returned" : selection != null ? "selection_cut" :
                    rerank != null && ranking.rerankScore() != null ? "rerank_cut" : "rank_cut";
            audit.add(new Candidate(key, ranking.rank(), pos, origins, ranking.rerankScore(), state));
        }
        var strategy = pool.routes().size() == 1 ? "single" : "multi";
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
                        millis(started), new Recall(strategy, pool.routes(), matches.size(), audit, selection));
        access.require(scope, LibraryAccess.Role.READER);
        return new SearchResult(matches.stream().limit(returned).toList(), trace);
    }

    private record Pool(
            RouteFusion.Result result,
            List<Route> routes,
            String backend,
            int vectorCount,
            int bm25Count,
            Double embeddingMs,
            Double vectorMs,
            Double bm25Ms,
            Double fusionMs) {}

    /** Cheap eligibility probe before spending a planning call. Search always rechecks its own snapshot. */
    public boolean hasPublished(LibraryScope scope) {
        return Boolean.TRUE.equals(snapshot.execute(status -> {
            access.require(scope, LibraryAccess.Role.READER);
            return db.queryForObject("""
                    SELECT EXISTS (
                      SELECT FROM groundedrun.readable_document d
                      JOIN groundedrun.document_version v ON v.document_id=d.id
                      JOIN groundedrun.version_index j ON j.version_id=v.id
                      WHERE d.library_id=? AND d.withdrawn_at IS NULL AND j.backend=? AND j.state='ready')
                    """, Boolean.class, scope.library(), catalog.active());
        }));
    }

    private List<UUID> published(LibraryScope principal, String active) {
        return db.queryForList("""
                SELECT DISTINCT ON (v.document_id) v.id FROM groundedrun.document_version v
                JOIN groundedrun.version_index j ON j.version_id=v.id AND j.backend=? AND j.state='ready'
                JOIN groundedrun.readable_document d ON d.id=v.document_id
                WHERE d.library_id=? AND d.withdrawn_at IS NULL
                ORDER BY v.document_id,v.number DESC
                """, UUID.class, active, principal.library());
    }

    // A hit identifies its parent section. Re-check publication in a fresh read snapshot,
    // then fetch nearby children of the same section in that version. Only paired operations
    // may span two adjacent subsections of the same named parent.
    public SearchResult section(LibraryScope scope, Trace first, List<String> anchors, String reason, boolean siblings) {
        long started = System.nanoTime();
        if (anchors.isEmpty() || anchors.size() > 2) throw new IllegalArgumentException("无效的章节锚点");
        var original = first.recall().candidates().stream().limit(RESULTS)
                .map(c -> UUID.fromString(c.chunkId())).toList();
        var seeds = anchors.stream().map(UUID::fromString).toList();
        if (!original.containsAll(seeds)) throw new IllegalArgumentException("章节锚点超出本轮命中范围");
        var section = snapshot.execute(status -> {
            access.require(scope, LibraryAccess.Role.READER);
            var backend = catalog.active();
            var versions = published(scope, backend);
            var matches = new ArrayList<Match>();
            var audit = new ArrayList<Candidate>();
            if (first.backend().equals(backend) && !versions.isEmpty()) {
                new NamedParameterJdbcTemplate(db).query("""
                    WITH neighbours AS (
                      SELECT DISTINCT ON (c.id) c.id, a.id AS anchor, c.ordinal - a.ordinal AS distance
                      FROM groundedrun.chunk a JOIN groundedrun.chunk c
                        ON c.version_id=a.version_id
                        AND c.ordinal BETWEEN a.ordinal-3 AND a.ordinal+3
                      WHERE a.id IN (:seeds) AND a.version_id IN (:versions)
                        AND btrim(a.heading)<>'' AND c.id NOT IN (:original)
                        AND (c.heading=a.heading OR (:siblings
                          AND a.heading LIKE '% / %' AND c.heading LIKE '% / %'
                          AND regexp_replace(c.heading,' / [^/]+$','')=regexp_replace(a.heading,' / [^/]+$','')))
                        AND NOT EXISTS (
                          SELECT 1 FROM groundedrun.chunk gap WHERE gap.version_id=a.version_id
                            AND gap.ordinal BETWEEN least(c.ordinal,a.ordinal) AND greatest(c.ordinal,a.ordinal)
                            AND gap.heading IS DISTINCT FROM a.heading AND gap.heading IS DISTINCT FROM c.heading)
                      ORDER BY c.id,abs(c.ordinal-a.ordinal),a.ordinal
                    )
                    SELECT c.id,c.body,c.heading,c.ordinal,c.location,v.id AS version_id,v.number,d.id AS document_id,
                           d.name,n.anchor,n.distance
                    FROM neighbours n JOIN groundedrun.chunk c ON c.id=n.id
                    JOIN groundedrun.document_version v ON v.id=c.version_id
                    JOIN groundedrun.readable_document d ON d.id=v.document_id
                    WHERE d.library_id=:library AND d.withdrawn_at IS NULL
                    ORDER BY abs(n.distance),d.name,c.ordinal,c.id LIMIT :cap
                    """, Map.of("seeds", seeds, "versions", versions, "original", original,
                        "library", scope.library(), "siblings", siblings, "cap", RESULTS), rs -> {
                    var doc = document(rs);
                    int rank = matches.size() + 1;
                    matches.add(new Match(doc, null));
                    var origin = new Position("section", null, null, rank, rs.getString("anchor"), rs.getInt("distance"));
                    audit.add(new Candidate(doc.getId(), rank, rank, List.of(origin), null, "returned"));
                });
            }
            var recall = new Recall("section", List.of(new Route("section", reason, 0, 0)), matches.size(), audit);
            return new SearchResult(matches, new Trace(first.mode(), backend, 0, 0, null, null, null,
                    null, null, millis(started), recall));
        });
        access.require(scope, LibraryAccess.Role.READER);
        return section;
    }

    public boolean recoveryEnabled() {
        return recovery;
    }

    /** Reopen the published scope. Probe an omitted action or literal, then mine bounded
     * neighbourhoods of both sets of anchors. The selector can only return IDs from this read. */
    public SearchResult recover(LibraryScope scope, Trace first, String probe,
                                Function<List<Match>, List<String>> select) {
        long started = System.nanoTime();
        var windows = new LinkedHashMap<String, Match>();
        var origins = new HashMap<String, Position>();
        var routes = new ArrayList<Route>();
        var keywordRanks = new HashMap<String, Integer>();
        var backend = snapshot.execute(status -> {
            access.require(scope, LibraryAccess.Role.READER);
            var active = catalog.active();
            if (!active.equals(first.backend())) return active;
            var versions = published(scope, active);
            if (versions.isEmpty()) return active;
            var seeds = new LinkedHashSet<UUID>();
            first.recall().candidates().stream().limit(CANDIDATES)
                    .forEach(c -> seeds.add(UUID.fromString(c.chunkId())));
            if (!probe.isBlank()) {
                var extra = bm25.search(scope.library(), versions, probe, Set.of(), CANDIDATES);
                for (var hit : extra) {
                    seeds.add(hit.id());
                    keywordRanks.put(hit.id().toString(), keywordRanks.size() + 1);
                }
                routes.add(new Route("probe", probe, 0, extra.size()));
            }
            if (seeds.isEmpty()) return active;
            new NamedParameterJdbcTemplate(db).query("""
                    WITH nearest AS (
                      SELECT DISTINCT ON (c.id) c.id, a.id AS anchor, c.ordinal-a.ordinal AS distance
                      FROM groundedrun.chunk a JOIN groundedrun.chunk c ON c.version_id=a.version_id
                        AND c.ordinal BETWEEN a.ordinal-7 AND a.ordinal+7
                      WHERE a.id IN (:seeds) AND a.version_id IN (:versions)
                      ORDER BY c.id,abs(c.ordinal-a.ordinal),a.ordinal
                    )
                    SELECT c.id,c.body,c.heading,c.ordinal,c.location,v.id AS version_id,v.number,d.id AS document_id,
                           d.name,n.anchor,n.distance
                    FROM nearest n JOIN groundedrun.chunk c ON c.id=n.id
                    JOIN groundedrun.document_version v ON v.id=c.version_id
                    JOIN groundedrun.readable_document d ON d.id=v.document_id
                    WHERE d.library_id=:library AND d.withdrawn_at IS NULL
                    ORDER BY d.name,v.id,c.ordinal
                    """, Map.of("seeds", seeds, "versions", versions, "library", scope.library()), rs -> {
                var doc = document(rs);
                windows.put(doc.getId(), new Match(doc, null));
                String anchor = rs.getString("anchor");
                Integer rank = keywordRanks.get(anchor);
                origins.put(doc.getId(), new Position(rank == null ? "primary" : "probe", null, rank,
                        windows.size(), anchor, rs.getInt("distance")));
            });
            return active;
        });
        var matches = new ArrayList<Match>();
        var audit = new ArrayList<Candidate>();
        access.require(scope, LibraryAccess.Role.READER);
        for (String id : select.apply(List.copyOf(windows.values())).stream().distinct().limit(8).toList()) {
            if (!windows.containsKey(id)) throw new IllegalArgumentException("补查片段超出范围");
            matches.add(windows.get(id));
            audit.add(new Candidate(id, matches.size(), matches.size(), List.of(origins.get(id)), null, "returned"));
        }
        access.require(scope, LibraryAccess.Role.READER);
        var recall = new Recall("recovery", routes, windows.size(), audit);
        int keywords = routes.stream().mapToInt(Route::keywords).sum();
        return new SearchResult(matches, new Trace(first.mode(), backend, 0, keywords, null, null, null,
                null, null, millis(started), recall));
    }

    private Document document(java.sql.ResultSet rs) throws java.sql.SQLException {
        return Document.builder()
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
                .build();
    }

    private Pool candidates(Query query, Mode mode, EvidencePlan plan) {
        int limit = plan == null ? CANDIDATES : plan.limit();
        if (!(query.context().get("libraryScope") instanceof LibraryScope principal))
            throw new IllegalStateException("缺少知识库访问范围");
        access.require(principal, LibraryAccess.Role.READER);
        String active = catalog.active();
        var versions = published(principal, active);
        var lanes = new ArrayList<Lane>();
        var codes = mode == Mode.VECTOR ? Set.<String>of() : BusinessCodes.codes(query.text());
        UUID run = (UUID) query.context().get("runId");
        String parentKey = (String) query.context().get("traceParent");
        var primary = lane(new RecallPlan.Query("primary", query.text()), principal, mode, versions, active, codes, limit, run, parentKey);
        lanes.add(primary);
        if (multiQuery && mode.fused() && !versions.isEmpty() && RecallPlan.eligible(query.text())
                && !exactHeading(query.text(), primary.matches())) {
            var terms = RetrievalTerms.entries(db, principal.library());
            var routes = RecallPlan.expand(query.text(), terms);
            if (plan != null) routes = plan.expand(query.text(), routes);
            for (var alternative : routes) {
                if (!alternative.text().equalsIgnoreCase(query.text()))
                    lanes.add(lane(alternative, principal, mode, versions, active, codes, limit, run, parentKey));
            }
        }
        var routes = lanes.stream().map(Lane::route).toList();
        long t = System.nanoTime();
        var combined = RouteFusion.merge(routes, lanes.stream().map(Lane::matches).toList());
        boolean populated = !versions.isEmpty();
        return new Pool(combined, routes, active,
                routes.stream().mapToInt(Route::vectors).sum(), routes.stream().mapToInt(Route::keywords).sum(),
                mode == Mode.BM25 || !populated ? null : lanes.stream().mapToDouble(Lane::embedding).sum(),
                mode == Mode.BM25 || !populated ? null : lanes.stream().mapToDouble(Lane::vector).sum(),
                mode == Mode.VECTOR || !populated ? null : lanes.stream().mapToDouble(Lane::keyword).sum(),
                mode.fused() ? lanes.stream().mapToDouble(Lane::fusion).sum() + millis(t) : null);
    }

    private boolean exactHeading(String input, List<Match> primary) {
        String title = SupportQuestion.clean(input).replaceFirst("[?？]$", "");
        return title.length() >= 8 && primary.stream().limit(RESULTS)
                .map(m -> (String) m.document().getMetadata().get("heading"))
                .anyMatch(h -> h != null && h.replaceFirst("[?？]$", "").endsWith(title));
    }

    private record Lane(Route route, List<Match> matches, double embedding, double vector,
                        double keyword, double fusion) {}

    private Lane lane(RecallPlan.Query query, LibraryScope principal, Mode mode, List<UUID> versions,
                      String active, Set<String> codes, int limit, UUID run, String parentKey) {
        List<ScoredChunk> vector = List.of(), keyword = List.of();
        double embeddingMs = 0, vectorMs = 0, bm25Ms = 0;
        if (mode != Mode.BM25 && !versions.isEmpty()) {
            long t = System.nanoTime();
            var embedding = model.query(query.text(), principal, run, "EMBEDDING.search", parentKey);
            embeddingMs = millis(t);
            t = System.nanoTime();
            vector = vectorSearch(embedding, versions, active, limit);
            vectorMs = millis(t);
        }
        if (mode != Mode.VECTOR && !versions.isEmpty()) {
            long t = System.nanoTime();
            keyword = bm25.search(principal.library(), versions, query.text(), codes, limit);
            bm25Ms = millis(t);
        }
        long t = System.nanoTime();
        var ordered = RankFusion.order(vector, keyword, mode);
        var fusionMs = millis(t);
        var matches = hydrate(principal.library(), versions, ordered, mode, codes);
        return new Lane(new Route(query.kind(), query.text(), vector.size(), keyword.size()),
                matches, embeddingMs, vectorMs, bm25Ms, fusionMs);
    }

    private List<ScoredChunk> vectorSearch(float[] vector, List<UUID> versions, String active, int limit) {
        var candidates = new ArrayList<ScoredChunk>();
        for (int start = 0; start < versions.size(); start += 256) {
            var scope = versions.subList(start, Math.min(start + 256, versions.size()));
            candidates.addAll(catalog.index(active).search(vector, scope, limit));
        }
        return candidates.stream()
                .sorted(
                        Comparator.comparingDouble(ScoredChunk::score)
                                .reversed()
                                .thenComparing(ScoredChunk::id))
                .limit(limit)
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
                        (rs, i) -> document(rs));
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
