package io.github.liqihua.groundedrun.knowledge;

import io.github.liqihua.groundedrun.access.WorkAccess;
import io.github.liqihua.groundedrun.access.LibraryAccess;
import io.github.liqihua.groundedrun.access.LibraryScope;

import io.github.liqihua.groundedrun.retrieval.IndexCatalog;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class KnowledgeService {
    public record Document(
            UUID id,
            String name,
            String sourceType,
            String sourceId,
            String sourceName,
            int latestVersion,
            OffsetDateTime updatedAt,
            String indexState,
            Integer searchableVersion,
            int indexedCount,
            int totalChunks,
            String indexError,
            String parseState,
            String parseError,
            OffsetDateTime withdrawnAt,
            String withdrawnBy) {}

    public record Version(
            UUID id,
            int number,
            int byteSize,
            OffsetDateTime createdAt,
            String originalName,
            String storageBackend,
            String parseState,
            String parseError) {}

    record Snapshot(
            Version version, String storageKey, String text, List<TextSplitter.Chunk> chunks) {}

    record Upload(UUID documentId, UUID versionId, int number, boolean reused) {}

    private final JdbcTemplate db;
    private final OriginalFiles originals;
    private final IndexCatalog catalog;
    private final ObjectMapper json;
    private final WorkAccess work;

    KnowledgeService(WorkAccess work,
            JdbcTemplate db, OriginalFiles originals, IndexCatalog catalog, ObjectMapper json) {
        this.work = work;
        this.json = json;
        this.db = db;
        this.originals = originals;
        this.catalog = catalog;
    }

    List<Document> list(UUID library) {
        return find(library, "", Integer.MAX_VALUE);
    }

    public List<Document> find(UUID library, String keyword, int limit) {
        String backend = catalog.active();
        return db.query(
                """
                SELECT d.*, s.name AS source_name, v.parse_state,v.parse_error,v.number AS latest_version,v.created_at AS updated_at,coalesce(j.state,'pending') AS index_state,
                       coalesce(j.indexed_count,0) AS indexed_count,j.error AS index_error,
                       (SELECT count(*) FROM groundedrun.chunk WHERE version_id=v.id) AS total_chunks,
                       (SELECT max(old.number) FROM groundedrun.document_version old
                        JOIN groundedrun.version_index idx ON idx.version_id=old.id
                        WHERE old.document_id=d.id AND d.withdrawn_at IS NULL AND idx.backend=? AND idx.state='ready') AS searchable_version
                FROM groundedrun.readable_document d JOIN LATERAL
                    (SELECT * FROM groundedrun.document_version WHERE document_id=d.id ORDER BY number DESC LIMIT 1) v ON true
                LEFT JOIN groundedrun.knowledge_source s ON s.id=d.source_ref
                LEFT JOIN groundedrun.version_index j ON j.version_id=v.id AND j.backend=?
                WHERE d.library_id=? AND (d.id::text=? OR position(lower(?) in lower(d.name))>0)
                ORDER BY (d.id::text=? OR lower(d.name)=lower(?)) DESC, v.created_at DESC,d.name,d.id LIMIT ?
                """,
                DataClassRowMapper.newInstance(Document.class),
                backend,
                backend,
                library, keyword, keyword, keyword, keyword, limit);
    }

    List<Version> versions(UUID id) {
        return versions(id, Integer.MAX_VALUE);
    }

    public List<Version> versions(UUID id, int limit) {
        var versions =
                db.query(
                        """
                        SELECT * FROM groundedrun.document_version WHERE document_id=? ORDER BY number DESC LIMIT ?
                        """,
                        DataClassRowMapper.newInstance(Version.class),
                        id, limit);
        if (versions.isEmpty()) throw missing();
        return versions;
    }

    @Transactional
    public void retryIndex(LibraryScope scope, UUID documentId, UUID versionId) {
        work.fence(scope, LibraryAccess.Role.EDITOR);
        int changed =
                db.update(
                        """
                        UPDATE groundedrun.version_index j SET state='pending',error=NULL,work_scope=?::jsonb FROM groundedrun.document_version v
                        WHERE v.id=j.version_id AND v.id=? AND v.document_id=? AND j.backend=? AND j.state='failed'
                          AND NOT EXISTS(SELECT 1 FROM groundedrun.document_version newer WHERE newer.document_id=v.document_id AND newer.number>v.number)
                        """,
                        work.encode(scope), versionId,
                        documentId,
                        catalog.active());
        if (changed == 0) throw new ResponseStatusException(HttpStatus.CONFLICT, "仅当前索引失败的最新版本可重试");
    }

    OriginalFiles.File previewPdf(UUID document, UUID version) {
        if (!Boolean.TRUE.equals(
                db.queryForObject(
                        """
                        SELECT EXISTS(SELECT 1 FROM groundedrun.document_version
                        WHERE document_id=? AND id=? AND lower(original_name) LIKE '%.pdf' AND parse_state='ready')
                        """,
                        Boolean.class, document, version))) throw missing();
        return originals.read(document, version);
    }

    @Transactional
    public void retryParse(LibraryScope scope, UUID documentId, UUID versionId) {
        work.fence(scope, LibraryAccess.Role.EDITOR);
        int changed =
                db.update(
                        """
                        UPDATE groundedrun.document_version SET parse_state='pending',parse_error=NULL,work_scope=?::jsonb
                        WHERE document_id=? AND id=? AND parse_state='failed'
                        """,
                        work.encode(scope), documentId,
                        versionId);
        if (changed == 0) throw new ResponseStatusException(HttpStatus.CONFLICT, "仅解析失败的版本可重试");
        db.update("""
                UPDATE groundedrun.version_index SET work_scope=?::jsonb,state='pending',error=NULL
                WHERE version_id=? AND state<>'ready'
                """, work.encode(scope), versionId);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Snapshot snapshot(UUID documentId, UUID versionId) {
        var version =
                db
                        .query(
                                "SELECT * FROM groundedrun.document_version WHERE document_id=? AND"
                                    + " id=?",
                                DataClassRowMapper.newInstance(Version.class),
                                documentId,
                                versionId)
                        .stream()
                        .findFirst()
                        .orElseThrow(KnowledgeService::missing);
        var chunks =
                db.query(
                        """
                        SELECT id,heading,start_offset,end_offset,location FROM groundedrun.chunk WHERE version_id=? ORDER BY ordinal
                        """,
                        (rs, i) ->
                                new TextSplitter.Chunk(
                                        rs.getObject(1, UUID.class),
                                        rs.getString(2),
                                        rs.getInt(3),
                                        rs.getInt(4),
                                        json.readValue(
                                                rs.getString(5),
                                                new TypeReference<Map<String, Object>>() {})),
                        versionId);
        String key =
                db.queryForObject(
                        "SELECT storage_key FROM groundedrun.document_version WHERE id=?",
                        String.class,
                        versionId);
        String text =
                switch (version.parseState()) {
                    case "legacy" ->
                            new String(
                                    originals.read(documentId, versionId).bytes(),
                                    StandardCharsets.UTF_8);
                    case "ready" ->
                            db.queryForObject(
                                    "SELECT body FROM groundedrun.parsed_document WHERE"
                                        + " version_id=?",
                                    String.class,
                                    versionId);
                    default -> "";
                };
        return new Snapshot(version, key, text, chunks);
    }

    @Transactional
    public Upload importFile(LibraryScope scope, UUID documentId, boolean createOnly, String filename, byte[] bytes) {
        String name = validate(filename, bytes);
        UUID library = scope.library();
        String hash = digest(bytes);
        UUID id = documentId;
        if (id == null) {
            db.update(
                    """
                    INSERT INTO groundedrun.document(id,library_id,name,source_type,source_id) VALUES (?,?,?,'upload',?)
                    ON CONFLICT (library_id,source_type,source_id) WHERE source_ref IS NULL DO NOTHING
                    """,
                    UUID.randomUUID(),
                    library,
                    name,
                    name);
            id =
                    db.queryForObject(
                            "SELECT id FROM groundedrun.document WHERE source_type='upload' AND"
                                + " source_id=? AND library_id=? FOR UPDATE",
                            UUID.class,
                            name, library);
        } else if (db.queryForList(
                        "SELECT id FROM groundedrun.document WHERE id=? AND library_id=? AND source_ref IS NULL FOR"
                            + " UPDATE",
                        UUID.class,
                        id,
                        library)
                .isEmpty()) {
            throw missing();
        }
        if (Boolean.TRUE.equals(
                db.queryForObject(
                        "SELECT withdrawn_at IS NOT NULL FROM groundedrun.document WHERE id=?",
                        Boolean.class,
                        id)))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "已下架的文档不能更新版本");
        var upload = storeVersion(scope, id, name, bytes, hash, createOnly, documentId == null);
        work.fence(scope, LibraryAccess.Role.EDITOR);
        return upload;
    }

    /** The sync worker holds the document lock and owns the surrounding transaction. */
    @Transactional
    public boolean importRemote(LibraryScope scope, UUID id, String filename, byte[] bytes) {
        String name = validate(filename, bytes);
        Upload upload = storeVersion(scope, id, name, bytes, digest(bytes), false, false);
        // A hidden document can miss a vector backend migration while its source is disabled.
        if (upload.reused()) catalog.enqueue(upload.versionId(), work.encode(scope));
        return !upload.reused();
    }

    private Upload storeVersion(LibraryScope scope, UUID id, String name, byte[] bytes, String hash,
                                boolean createOnly, boolean matchHistory) {
        record Revision(UUID id, int number, String sha256, String originalName) {}
        var latest =
                db
                        .query(
                                """
                                SELECT id,number,sha256,original_name FROM groundedrun.document_version WHERE document_id=? ORDER BY number DESC LIMIT 1
                                """,
                                DataClassRowMapper.newInstance(Revision.class),
                                id)
                        .stream()
                        .findFirst();
        if (latest.isPresent()) {
            var v = latest.get();
            if (v.sha256().equals(hash)
                    && DocumentParser.extension(v.originalName())
                            .equals(DocumentParser.extension(name)))
                return new Upload(id, v.id(), v.number(), true);
            if (createOnly)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "已有同名文档，请选择该文档并上传新版本");
            if (matchHistory) {
                // Older clients use filename-based imports and expect a re-upload to open the
                // existing revision.
                var old =
                        db.query(
                                """
                                SELECT id,number,sha256,original_name FROM groundedrun.document_version WHERE document_id=? AND sha256=? AND lower(substring(original_name from '[^.]+$'))=? ORDER BY number DESC LIMIT 1
                                """,
                                DataClassRowMapper.newInstance(Revision.class),
                                id,
                                hash,
                                DocumentParser.extension(name));
                if (!old.isEmpty())
                    return new Upload(id, old.getFirst().id(), old.getFirst().number(), true);
            }
        }
        var location = originals.save(hash, bytes);
        UUID version = UUID.randomUUID();
        int number = latest.map(v -> v.number() + 1).orElse(1);
        db.update(
                """
                INSERT INTO groundedrun.document_version(id,document_id,number,byte_size,storage_backend,storage_bucket,storage_key,sha256,original_name,work_scope)
                VALUES (?,?,?,?,?,?,?,?,?,?::jsonb)
                """,
                version,
                id,
                number,
                bytes.length,
                location.storageBackend(),
                location.storageBucket(),
                location.storageKey(),
                hash,
                name, work.encode(scope));
        catalog.enqueue(version, work.encode(scope));
        return new Upload(id, version, number, false);
    }

    @Transactional
    public void withdraw(LibraryScope scope, UUID document) {
        work.beforeCommit(scope, LibraryAccess.Role.OWNER);
        db.update(
                """
                UPDATE groundedrun.document SET withdrawn_at=now(),withdrawn_by=?
                WHERE id=? AND library_id=? AND withdrawn_at IS NULL
                """,
                scope.username(),
                document,
                scope.library());
    }

    private String validate(String filename, byte[] bytes) {
        String name =
                Normalizer.normalize(filename == null ? "" : filename.strip(), Normalizer.Form.NFC);
        if (name.length() > 255
                || name.contains("/")
                || name.contains("\\")
                || name.chars().anyMatch(Character::isISOControl)) throw invalid("文件名无效");
        String ext = DocumentParser.extension(name);
        if (!name.contains(".")
                || !Set.of("md", "txt", "pdf", "doc", "docx", "xls", "xlsx").contains(ext))
            throw invalid("支持 MD、TXT、PDF、DOC、DOCX、XLS 和 XLSX 文件");
        if (bytes.length == 0) throw invalid("文件为空");
        if (bytes.length > 20 * 1024 * 1024) throw invalid("文件不能超过 20 MiB");
        if (!ext.equals("md") && !ext.equals("txt")) return name;
        if (bytes.length > 2 * 1024 * 1024) throw invalid("文本文件不能超过 2 MiB");
        try {
            String text =
                    StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            if (text.isBlank() || text.indexOf('\0') >= 0) throw invalid("文件为空或包含非文本数据");
        } catch (CharacterCodingException e) {
            throw invalid("请上传 UTF-8 编码的文本");
        }
        return name;
    }

    static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ResponseStatusException invalid(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到文档或版本");
    }
}
