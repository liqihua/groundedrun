package io.github.liqihua.groundedrun.retrieval;

import io.github.liqihua.groundedrun.access.LibraryScope;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
class MilvusIndex implements VectorIndex {
    private final RestClient client;
    private final String collection;
    private final ObjectMapper json;
    private final LocalEmbeddings model;
    private final JdbcTemplate db;
    private boolean initialized;

    @org.springframework.beans.factory.annotation.Autowired
    MilvusIndex(
            @Value("${groundedrun.milvus.endpoint}") String endpoint,
            @Value("${groundedrun.milvus.collection}") String collection,
            @Value("${groundedrun.milvus.token}") String token,
            ObjectMapper json,
            LocalEmbeddings model,
            JdbcTemplate db) {
        var transport = new SimpleClientHttpRequestFactory();
        transport.setConnectTimeout(Duration.ofSeconds(3));
        transport.setReadTimeout(Duration.ofSeconds(30));
        var builder =
                RestClient.builder().baseUrl(endpoint + "/v2/vectordb/").requestFactory(transport);
        if (!token.isBlank()) builder.defaultHeader("Authorization", "Bearer " + token);
        this.client = builder.build();
        this.collection = collection;
        this.json = json;
        this.model = model;
        this.db = db;
    }

    private MilvusIndex(MilvusIndex documents) {
        var transport = new SimpleClientHttpRequestFactory();
        transport.setConnectTimeout(Duration.ofSeconds(1));
        transport.setReadTimeout(Duration.ofSeconds(3));
        this.client = documents.client.mutate().requestFactory(transport).build();
        this.collection = documents.collection + "_experience";
        this.model = documents.model;
        this.json = documents.json;
        this.db = documents.db;
    }

    MilvusIndex experiences() {
        return new MilvusIndex(this);
    }

    void putExperience(UUID id, float[] embedding) {
        initialize();
        var row = Map.of("id", id, "version_id", id, "cache_key", id.toString(), "embedding", embedding);
        post("entities/upsert", Map.of("data", List.of(row)));
    }

    public String backend() {
        return "milvus";
    }

    private JsonNode post(String route, Map<String, ?> parameters) {
        var body = new HashMap<String, Object>(parameters);
        body.put("collectionName", collection);
        try {
            var result =
                    client.post()
                            .uri(route)
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(body)
                            .retrieve()
                            .body(JsonNode.class);
            if (result == null || result.path("code").asInt(-1) != 0) {
                throw new ResponseStatusException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "Milvus "
                                + route
                                + " 失败 ("
                                + (result == null ? "无响应" : result.path("code").asText())
                                + ")");
            }
            return result.path("data");
        } catch (RestClientException e) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE, "Milvus 连接或请求失败，请检查服务与访问凭据", e);
        }
    }

    private synchronized void initialize() {
        if (initialized) return;
        if (!post("collections/has", Map.of()).path("has").asBoolean()) {
            var fields =
                    List.of(
                            Map.of(
                                    "fieldName",
                                    "id",
                                    "dataType",
                                    "VarChar",
                                    "isPrimary",
                                    true,
                                    "elementTypeParams",
                                    Map.of("max_length", "36")),
                            Map.of(
                                    "fieldName",
                                    "version_id",
                                    "dataType",
                                    "VarChar",
                                    "elementTypeParams",
                                    Map.of("max_length", "36")),
                            Map.of(
                                    "fieldName",
                                    "cache_key",
                                    "dataType",
                                    "VarChar",
                                    "elementTypeParams",
                                    Map.of("max_length", "64")),
                            Map.of(
                                    "fieldName",
                                    "embedding",
                                    "dataType",
                                    "FloatVector",
                                    "elementTypeParams",
                                    Map.of("dim", "512")));
            post(
                    "collections/create",
                    Map.of(
                            "schema",
                            Map.of("autoID", false, "fields", fields),
                            "indexParams",
                            List.of(
                                    Map.of(
                                            "fieldName",
                                            "embedding",
                                            "indexName",
                                            "embedding_idx",
                                            "metricType",
                                            "COSINE",
                                            "indexType",
                                            "AUTOINDEX"))));
        }
        post("collections/load", Map.of());
        initialized = true;
    }

    private String in(String field, Collection<?> values) {
        return field + " in " + json.writeValueAsString(values);
    }

    public void write(UUID version, List<Passage> chunks, LibraryScope scope) {
        initialize();
        var keys = chunks.stream().map(Passage::cacheKey).distinct().toList();
        var vectors = new HashMap<String, float[]>();
        var cached =
                post(
                        "entities/query",
                        Map.of(
                                "filter",
                                in("cache_key", keys),
                                "limit",
                                32,
                                "consistencyLevel",
                                "Strong",
                                "outputFields",
                                List.of("cache_key", "embedding")));
        for (var item : cached) {
            vectors.put(
                    item.path("cache_key").asText(),
                    json.treeToValue(item.path("embedding"), float[].class));
        }
        // Reuse already-computed pgvector embeddings when backfilling an existing installation.
        if (vectors.size() < keys.size()
                && Boolean.TRUE.equals(
                        db.queryForObject(
                                "SELECT to_regclass('groundedrun.embedding_cache') IS NOT NULL",
                                Boolean.class))) {
            new NamedParameterJdbcTemplate(db)
                    .query(
                            "SELECT cache_key,embedding::text FROM groundedrun.embedding_cache"
                                + " WHERE cache_key IN (:keys)",
                            Map.of("keys", keys),
                            (org.springframework.jdbc.core.RowCallbackHandler)
                                    rs ->
                                            vectors.put(
                                                    rs.getString(1),
                                                    json.readValue(
                                                            rs.getString(2), float[].class)));
        }
        var rows = new ArrayList<Map<String, Object>>();
        for (var chunk : chunks) {
            var vector =
                    vectors.computeIfAbsent(chunk.cacheKey(), key -> model.passage(chunk.input(), scope, version, "EMBEDDING.document"));
            rows.add(
                    Map.of(
                            "id",
                            chunk.id(),
                            "version_id",
                            version,
                            "cache_key",
                            chunk.cacheKey(),
                            "embedding",
                            vector));
        }
        post("entities/upsert", Map.of("data", rows));
    }

    public List<ScoredChunk> search(float[] vector, List<UUID> versions, int limit) {
        initialize();
        var rows =
                post(
                        "entities/search",
                        Map.of(
                                "data",
                                List.of(vector),
                                "annsField",
                                "embedding",
                                "limit",
                                limit,
                                "filter",
                                in("version_id", versions),
                                "consistencyLevel",
                                "Strong",
                                "outputFields",
                                List.of("id")));
        var hits = new ArrayList<ScoredChunk>();
        for (var row : rows)
            hits.add(
                    new ScoredChunk(
                            UUID.fromString(row.path("id").asText()),
                            row.path("distance").asDouble()));
        return hits;
    }

    public long count(UUID version) {
        initialize();
        var rows =
                post(
                        "entities/query",
                        Map.of(
                                "filter",
                                in("version_id", List.of(version)),
                                "consistencyLevel",
                                "Strong",
                                "outputFields",
                                List.of("count(*)")));
        return rows.path(0).path("count(*)").asLong(-1);
    }

    public void clear(UUID version) {
        initialize();
        post("entities/delete", Map.of("filter", in("version_id", List.of(version))));
    }
}
