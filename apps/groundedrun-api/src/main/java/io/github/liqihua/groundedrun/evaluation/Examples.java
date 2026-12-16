package io.github.liqihua.groundedrun.evaluation;

import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.retrieval.IndexCatalog;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.util.*;

@Repository
class Examples {
    static final int LIMIT = 200;
    record Example(String question, List<String> context, String expectedAnswer, List<UUID> expectedChunkIds,
                   Boolean abstain) {
        Example {
            abstain = Boolean.TRUE.equals(abstain);
        }
    }
    record Item(UUID id, Example example, UUID originRunId, boolean stale) {}
    record Corpus(String backend, String fingerprint) {}
    record Origin(UUID run, UUID chunk) {}

    private final JdbcTemplate db;
    private final IndexCatalog catalog;
    private final ObjectMapper json;

    Examples(JdbcTemplate db, IndexCatalog catalog, ObjectMapper json) {
        this.db = db;
        this.catalog = catalog;
        this.json = json;
    }

    static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到可访问的评测记录");
    }

    static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    static String text(String value, int max, String field) {
        if (value == null || value.isBlank() || value.indexOf(0) >= 0 || value.length() > max)
            throw bad(field + "不能为空，最多 " + max + " 个字符");
        return value.strip();
    }

    String dataset(LibraryScope scope, UUID dataset, boolean lock) {
        return db.queryForList("""
                SELECT name FROM groundedrun.evaluation_dataset
                WHERE library_id=? AND username=? AND id=? AND NOT archived
                """ + (lock ? " FOR UPDATE" : ""), String.class, scope.library(), scope.username(), dataset)
                .stream().findFirst().orElseThrow(Examples::missing);
    }

    // Same publication boundary as KnowledgeRetriever. Never compare strategies across two corpora.
    private static final String PUBLISHED = """
            SELECT DISTINCT ON (v.document_id) v.id, d.name FROM groundedrun.document_version v
            JOIN groundedrun.version_index i ON i.version_id=v.id AND i.backend=? AND i.state='ready'
            JOIN groundedrun.readable_document d ON d.id=v.document_id
            WHERE d.library_id=? AND d.withdrawn_at IS NULL ORDER BY v.document_id,v.number DESC
            """;

    Corpus corpus(LibraryScope scope) {
        String backend = catalog.active();
        String hash = db.queryForObject("WITH published AS (" + PUBLISHED + """
                ) SELECT md5(coalesce(string_agg(id::text || name, ',' ORDER BY id),'')) FROM published
                """, String.class, backend, scope.library());
        return new Corpus(backend, hash);
    }

    List<Item> list(LibraryScope scope, UUID dataset) {
        return db.query("WITH published AS (" + PUBLISHED + """
                ) SELECT c.*, EXISTS (
                    SELECT 1 FROM jsonb_array_elements_text(c.payload->'expectedChunkIds') a
                    JOIN groundedrun.chunk x ON x.id=a.value::uuid
                    WHERE NOT EXISTS (SELECT 1 FROM published p WHERE p.id=x.version_id)
                ) AS stale FROM groundedrun.visible_case c
                WHERE dataset_id=? AND NOT archived AND library_id=? AND username=?
                ORDER BY created_at,id
                """, (r,i) -> new Item(r.getObject("id", UUID.class), json.readValue(r.getString("payload"), Example.class),
                r.getObject("origin_run", UUID.class), r.getBoolean("stale")),
                catalog.active(), scope.library(), dataset, scope.library(), scope.username());
    }

    Origin feedback(LibraryScope scope, UUID run) {
        if (run == null) return new Origin(null, null);
        return db.query("""
                SELECT chunk_id FROM groundedrun.personal_run
                WHERE id=? AND library_id=? AND username=? AND rating IS NOT NULL
                """, (r,i) -> new Origin(run, r.getObject(1, UUID.class)), run, scope.library(), scope.username())
                .stream().findFirst().orElseThrow(Examples::missing);
    }

    Origin archive(LibraryScope scope, UUID dataset, UUID id) {
        return db.query("""
                UPDATE groundedrun.evaluation_case c SET archived=true FROM groundedrun.visible_case v
                WHERE v.id=c.id AND v.library_id=? AND v.username=? AND c.dataset_id=? AND c.id=? AND NOT c.archived
                RETURNING c.origin_run,c.origin_chunk
                """, (r,i) -> new Origin(r.getObject(1, UUID.class), r.getObject(2, UUID.class)),
                scope.library(), scope.username(), dataset, id).stream().findFirst().orElseThrow(Examples::missing);
    }

    void append(LibraryScope scope, UUID dataset, List<Example> items, Origin origin) {
        if (items.isEmpty()) throw bad("样例不能为空");
        int count = db.queryForObject("""
                SELECT count(*) FROM groundedrun.evaluation_case WHERE dataset_id=? AND NOT archived
                """, Integer.class, dataset);
        if (items.size() + count > LIMIT) throw bad("每个数据集最多 " + LIMIT + " 条样例");
        int row = 0;
        for (Example raw : items) {
            row++;
            try {
                Example item = clean(raw);
                if (!item.expectedChunkIds().isEmpty()) {
                    Integer visible = db.queryForObject("WITH published AS (" + PUBLISHED + """
                            ) SELECT count(*) FROM groundedrun.chunk x JOIN published p ON p.id=x.version_id
                            WHERE x.id IN (SELECT value::uuid FROM jsonb_array_elements_text(?::jsonb))
                            """, Integer.class, catalog.active(), scope.library(), json.writeValueAsString(item.expectedChunkIds()));
                    if (visible != item.expectedChunkIds().size()) throw bad("预期片段不属于当前知识库可检索的版本");
                }
                db.update("""
                        INSERT INTO groundedrun.evaluation_case(id,dataset_id,payload,origin_run,origin_chunk,created_at)
                        VALUES(?,?,?::jsonb,?,?,clock_timestamp())
                        """, UUID.randomUUID(), dataset, json.writeValueAsString(item), origin.run(), origin.chunk());
            } catch (ResponseStatusException invalid) {
                throw bad("第 " + row + " 条样例，" + invalid.getReason());
            }
        }
    }

    private static Example clean(Example raw) {
        if (raw == null) throw bad("样例为空");
        String question = text(raw.question(), 512, "问题");
        var history = raw.context() == null ? List.<String>of() : raw.context();
        if (history.size() > 4) throw bad("最多填写四轮上文问题");
        String expected = raw.expectedAnswer() == null || raw.expectedAnswer().isBlank()
                ? "" : text(raw.expectedAnswer(), 4000, "预期答案");
        List<UUID> ids = raw.expectedChunkIds() == null ? List.of() : raw.expectedChunkIds().stream().distinct().toList();
        if (ids.size() > 10 || ids.stream().anyMatch(Objects::isNull)) throw bad("最多选择 10 个有效片段");
        if (raw.abstain() && (!expected.isEmpty() || !ids.isEmpty())) throw bad("拒答样例不能包含预期答案或引用");
        if (!raw.abstain() && expected.isEmpty() && ids.isEmpty()) throw bad("请填写预期答案或选择预期引用");
        return new Example(question, history.stream().map(q -> text(q, 512, "上文")).toList(), expected, ids, raw.abstain());
    }
}
