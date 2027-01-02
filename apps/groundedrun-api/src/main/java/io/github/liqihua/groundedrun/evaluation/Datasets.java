package io.github.liqihua.groundedrun.evaluation;

import io.github.liqihua.groundedrun.access.WorkAccess;
import io.github.liqihua.groundedrun.access.LibraryAccess;

import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.evaluation.Examples.Example;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static io.github.liqihua.groundedrun.evaluation.Examples.*;

@RestController
@RequestMapping("/chat/evaluation/datasets")
class Datasets {
    record Name(String name) {}
    record Dataset(UUID id, String name, int count) {}
    private final Examples examples;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final WorkAccess work;

    Datasets(WorkAccess work, Examples examples, JdbcTemplate db, ObjectMapper json) {
        this.work = work;
        this.examples = examples;
        this.db = db;
        this.json = json;
    }

    @GetMapping
    List<Dataset> list(@RequestAttribute("scope") LibraryScope scope) {
        return db.query("""
                SELECT d.id,d.name,count(c.id) AS count FROM groundedrun.evaluation_dataset d
                LEFT JOIN groundedrun.visible_case c ON c.dataset_id=d.id AND NOT c.archived
                WHERE d.library_id=? AND d.username=? AND NOT d.archived
                GROUP BY d.id ORDER BY d.created_at DESC,d.id
                """, (r,i) -> new Dataset(r.getObject("id", UUID.class), r.getString("name"), r.getInt("count")),
                scope.library(), scope.username());
    }

    record Target(UUID chunkId, UUID documentId, String documentName, UUID versionId, int versionNumber,
                  int ordinal, String heading, Map<?, ?> location) {}

    @GetMapping("/targets")
    List<Target> targets(@RequestAttribute("scope") LibraryScope scope, @RequestParam List<UUID> ids) {
        if (ids.size() > 10) throw bad("最多查询 10 个片段");
        return db.query("""
                SELECT c.id,d.id,d.name,v.id,v.number,c.ordinal,c.heading,c.location FROM groundedrun.chunk c
                JOIN groundedrun.document_version v ON v.id=c.version_id
                JOIN groundedrun.readable_document d ON d.id=v.document_id
                WHERE d.library_id=? AND c.id IN (SELECT value::uuid FROM jsonb_array_elements_text(?::jsonb))
                """, (r,i) -> new Target(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getString(3),
                r.getObject(4,UUID.class),r.getInt(5),r.getInt(6),r.getString(7),
                json.readValue(r.getString(8),Map.class)), scope.library(),json.writeValueAsString(ids));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Dataset create(@RequestAttribute("scope") LibraryScope scope, @RequestBody Name input) {
        work.beforeCommit(scope, LibraryAccess.Role.READER);
        String name = text(input.name(), 100, "数据集名称");
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO groundedrun.evaluation_dataset(id,library_id,username,name) VALUES (?,?,?,?)",
                id, scope.library(), scope.username(), name);
        return new Dataset(id, name, 0);
    }

    @PutMapping("/{dataset}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void rename(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID dataset, @RequestBody Name input) {
        work.beforeCommit(scope, LibraryAccess.Role.READER);
        if (db.update("""
                UPDATE groundedrun.evaluation_dataset SET name=? WHERE id=? AND library_id=? AND username=? AND NOT archived
                """, text(input.name(),100,"数据集名称"), dataset, scope.library(), scope.username()) != 1) throw missing();
    }

    @DeleteMapping("/{dataset}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void delete(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID dataset) {
        work.beforeCommit(scope, LibraryAccess.Role.READER);
        examples.dataset(scope, dataset, true);
        if (Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM groundedrun.evaluation_job WHERE dataset_id=? AND status IN ('queued','running'))
                """, Boolean.class, dataset))) throw conflict("请先停止正在执行的评测任务");
        db.update("UPDATE groundedrun.evaluation_dataset SET archived=true WHERE id=?", dataset);
    }

    @GetMapping("/{dataset}/cases")
    List<Item> cases(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID dataset) {
        examples.dataset(scope, dataset, false);
        return examples.list(scope, dataset);
    }

    @PostMapping("/{dataset}/cases")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void add(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID dataset,
                    @RequestParam(required=false) UUID originRunId, @RequestBody Example example) {
        work.beforeCommit(scope, LibraryAccess.Role.READER);
        examples.dataset(scope, dataset, true);
        examples.append(scope, dataset, List.of(example), examples.feedback(scope, originRunId));
    }

    @PutMapping("/{dataset}/cases/{caseId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void update(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID dataset,
                       @PathVariable UUID caseId, @RequestBody Example example) {
        work.beforeCommit(scope, LibraryAccess.Role.READER);
        examples.dataset(scope, dataset, true);
        var origin = examples.archive(scope, dataset, caseId);
        examples.append(scope, dataset, List.of(example), origin);
    }

    @DeleteMapping("/{dataset}/cases/{caseId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void remove(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID dataset, @PathVariable UUID caseId) {
        work.beforeCommit(scope, LibraryAccess.Role.READER);
        examples.dataset(scope, dataset, true);
        examples.archive(scope, dataset, caseId);
    }

    @PostMapping("/{dataset}/import")
    @Transactional
    public Map<String,Integer> upload(@RequestAttribute("scope") LibraryScope scope, @PathVariable UUID dataset,
                                      @RequestParam MultipartFile file) {
        work.beforeCommit(scope, LibraryAccess.Role.READER);
        if (file.isEmpty() || file.getSize() > 2097152) throw bad("请上传不超过 2 MB 的 UTF-8 文件");
        String name = Objects.toString(file.getOriginalFilename(),"").toLowerCase(Locale.ROOT);
        if (!name.endsWith(".csv") && !name.endsWith(".json")) throw bad("仅支持 JSON 数组或 CSV 文件");
        List<Example> rows;
        try {
            String data = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(file.getBytes()))
                    .toString().replaceFirst("^\uFEFF", "");
            rows = name.endsWith(".csv") ? csv(data) :
                    json.readerFor(new TypeReference<List<Example>>() {})
                            .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                            .readValue(data);
        } catch (IOException | IllegalArgumentException | java.io.UncheckedIOException | tools.jackson.core.JacksonException e) {
            throw bad("导入格式无效，请检查 UTF-8 编码、字段名称与格式");
        }
        if (rows == null) throw bad("请提供样例数组");
        examples.dataset(scope, dataset, true);
        examples.append(scope, dataset, rows, new Origin(null,null));
        return Map.of("imported", rows.size());
    }

    private static List<Example> csv(String data) throws IOException {
        try (var parser = CSVParser.parse(data, CSVFormat.RFC4180.builder().setHeader()
                .setSkipHeaderRecord(true).setIgnoreEmptyLines(true).get())) {
            var columns = parser.getHeaderNames();
            if (!columns.contains("question") || columns.stream().distinct().count() != columns.size()
                    || !Set.of("question","expectedAnswer","expectedChunkIds","abstain","context").containsAll(columns))
                throw bad("CSV 表头需包含 question，且只能使用模板中的字段");
            List<Example> rows = new ArrayList<>();
            for (CSVRecord row : parser) {
                if (rows.size() >= LIMIT) throw bad("导入条数超限");
                if (!row.isConsistent()) throw bad("CSV 第 " + row.getRecordNumber() + " 条样例列数不符");
                var fields = row.toMap();
                String flag = fields.getOrDefault("abstain","").strip().toLowerCase(Locale.ROOT);
                if (!Set.of("", "false", "true").contains(flag)) throw bad("abstain 仅支持 true 或 false");
                String ids = fields.getOrDefault("expectedChunkIds","").strip();
                rows.add(new Example(row.get("question"), fields.getOrDefault("context","").lines().toList(),
                        fields.get("expectedAnswer"), ids.isBlank() ? List.of() :
                        Arrays.stream(ids.split("\\|",-1)).map(String::strip).map(UUID::fromString).toList(),
                        Boolean.parseBoolean(flag)));
            }
            return rows;
        }
    }
}
