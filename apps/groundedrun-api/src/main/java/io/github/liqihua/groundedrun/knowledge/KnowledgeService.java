package io.github.liqihua.groundedrun.knowledge;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class KnowledgeService {
    record Document(UUID id, String name, String sourceType, String sourceId,
                    int latestVersion, OffsetDateTime updatedAt, String indexState, Integer searchableVersion) {}
    record Version(UUID id, int number, int byteSize, OffsetDateTime createdAt) {}
    record Snapshot(Version version, String storageKey, String text, List<TextSplitter.Chunk> chunks) {}
    record Upload(UUID documentId, UUID versionId, int number, boolean reused) {}

    private final JdbcTemplate db;
    private final OriginalStore originals;

    KnowledgeService(JdbcTemplate db, OriginalStore originals) {
        this.db = db;
        this.originals = originals;
    }

    List<Document> list() {
        return db.query("""
            SELECT d.*, v.number AS latest_version, v.created_at AS updated_at, v.index_state,
                   (SELECT max(number) FROM groundedrun.document_version
                    WHERE document_id = d.id AND index_state = 'ready') AS searchable_version
            FROM groundedrun.document d
            JOIN LATERAL (SELECT number, created_at, index_state FROM groundedrun.document_version
                          WHERE document_id = d.id ORDER BY number DESC LIMIT 1) v ON true
            ORDER BY v.created_at DESC, d.name
            """, DataClassRowMapper.newInstance(Document.class));
    }

    List<Version> versions(UUID id) {
        var versions = db.query("""
            SELECT id, number, byte_size, created_at FROM groundedrun.document_version
            WHERE document_id = ? ORDER BY number DESC
            """, DataClassRowMapper.newInstance(Version.class), id);
        if (versions.isEmpty()) throw missing();
        return versions;
    }

    void retryIndex(UUID documentId, UUID versionId) {
        int changed = db.update("""
            UPDATE groundedrun.document_version v SET index_state = 'pending'
            WHERE id = ? AND document_id = ? AND index_state = 'failed'
              AND NOT EXISTS (SELECT 1 FROM groundedrun.document_version newer
                              WHERE newer.document_id = v.document_id AND newer.number > v.number)
            """, versionId, documentId);
        if (changed == 0) throw new ResponseStatusException(HttpStatus.CONFLICT, "仅当前索引失败的最新版本可重试");
    }

    Snapshot snapshot(UUID documentId, UUID versionId) {
        record Stored(UUID id, int number, int byteSize, OffsetDateTime createdAt, String storageKey) {}
        var stored = db.query("""
            SELECT id, number, byte_size, created_at, storage_key FROM groundedrun.document_version
            WHERE document_id = ? AND id = ?
            """, DataClassRowMapper.newInstance(Stored.class), documentId, versionId)
            .stream().findFirst().orElseThrow(KnowledgeService::missing);
        var chunks = db.query("""
            SELECT id, heading, start_offset, end_offset FROM groundedrun.chunk WHERE version_id = ? ORDER BY ordinal
            """, DataClassRowMapper.newInstance(TextSplitter.Chunk.class), versionId);
        var version = new Version(stored.id(), stored.number(), stored.byteSize(), stored.createdAt());
        return new Snapshot(version, stored.storageKey(), new String(originals.read(stored.storageKey()), StandardCharsets.UTF_8), chunks);
    }

    @Transactional
    public Upload importFile(String filename, byte[] bytes) {
        String name = Normalizer.normalize(filename == null ? "" : filename.strip(), Normalizer.Form.NFC);
        if (name.length() > 255 || name.contains("/") || name.contains("\\") || name.chars().anyMatch(Character::isISOControl))
            throw invalid("文件名无效");
        String lower = name.toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".md") && !lower.endsWith(".txt")) throw invalid("仅支持 .md 和 .txt 文件");
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw invalid("请上传 UTF-8 编码的文本");
        }
        if (text.indexOf('\0') >= 0) throw invalid("文件包含非文本数据");
        String hash = digest(bytes);
        // The unique source row serializes revisions of the same local document.
        db.update("""
            INSERT INTO groundedrun.document(id, name, source_type, source_id) VALUES (?, ?, 'upload', ?)
            ON CONFLICT (source_type, source_id) DO NOTHING
            """, UUID.randomUUID(), name, name);
        UUID id = db.queryForObject("""
            SELECT id FROM groundedrun.document WHERE source_type = 'upload' AND source_id = ? FOR UPDATE
            """, UUID.class, name);
        var existing = db.query("""
            SELECT id, number FROM groundedrun.document_version WHERE document_id = ? AND sha256 = ?
            """, (rs, i) -> new Upload(id, rs.getObject("id", UUID.class), rs.getInt("number"), true), id, hash);
        if (!existing.isEmpty()) return existing.getFirst();

        var chunks = TextSplitter.split(text, lower.endsWith(".md"));
        if (chunks.isEmpty()) throw invalid("文件没有可切分的正文");
        UUID version = UUID.randomUUID();
        String key = "sha256/" + hash.substring(0, 2) + "/" + hash;
        int number = db.queryForObject("""
            INSERT INTO groundedrun.document_version(id, document_id, number, byte_size, storage_key, sha256)
            SELECT ?, ?, COALESCE(MAX(number), 0) + 1, ?, ?, ? FROM groundedrun.document_version WHERE document_id = ?
            RETURNING number
            """, Integer.class, version, id, bytes.length, key, hash, id);
        db.batchUpdate("""
            INSERT INTO groundedrun.chunk(id, version_id, ordinal, heading, start_offset, end_offset)
            VALUES (?, ?, ?, ?, ?, ?)
            """, new org.springframework.jdbc.core.BatchPreparedStatementSetter() {
                public int getBatchSize() { return chunks.size(); }
                public void setValues(java.sql.PreparedStatement ps, int i) throws java.sql.SQLException {
                    var chunk = chunks.get(i);
                    ps.setObject(1, chunk.id());
                    ps.setObject(2, version);
                    ps.setInt(3, i + 1);
                    ps.setString(4, chunk.heading());
                    ps.setInt(5, chunk.startOffset());
                    ps.setInt(6, chunk.endOffset());
                }
            });
        originals.put(key, bytes);
        return new Upload(id, version, number, false);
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
