package io.github.liqihua.groundedrun.retrieval;

import jakarta.annotation.PreDestroy;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.cjk.CJKAnalyzer;
import org.apache.lucene.analysis.miscellaneous.PerFieldAnalyzerWrapper;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.SortedDocValuesField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.*;
import org.apache.lucene.search.similarities.BM25Similarity;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.util.BytesRef;
import org.apache.lucene.util.QueryBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/** Derived per-library index. Only immutable, published versions are eligible. */
@Component
final class Bm25Index {
    private static final Pattern CODE = Pattern.compile("[a-z0-9]+(?:[-_.][a-z0-9]+)+");
    private static final Sort ORDER =
            new Sort(SortField.FIELD_SCORE, new SortField("id", SortField.Type.STRING));
    private final Object[] locks = IntStream.range(0, 64).mapToObj(i -> new Object()).toArray();
    private final Analyzer analyzer =
            new PerFieldAnalyzerWrapper(new CJKAnalyzer(), Map.of("chars",new StandardAnalyzer()));
    private final JdbcTemplate db;
    private final Path root;

    Bm25Index(JdbcTemplate db, @Value("${groundedrun.lucene-dir}") Path root) {
        this.db = db;
        this.root = root.resolve("cjk-char-v1");
    }

    @PreDestroy
    void close() {
        analyzer.close();
    }

    static Set<String> codes(String text) {
        var result = new HashSet<String>();
        CODE.matcher(text.toLowerCase(Locale.ROOT))
                .results()
                .forEach(
                        match -> {
                            String code = match.group();
                            if (code.chars().anyMatch(Character::isDigit)
                                    && code.chars().anyMatch(Character::isLetter)) result.add(code);
                        });
        return result;
    }

    List<ScoredChunk> search(
            UUID library, List<UUID> versions, String question, Set<String> codes, int limit) {
        // Adjacent CJK pairs carry most of the relevance. Individual characters keep
        // paraphrases with no consecutive overlap from disappearing entirely.
        var builder = new BooleanQuery.Builder();
        var terms = new QueryBuilder(analyzer);
        String bounded = question.substring(0, Math.min(question.length(), 480));
        Query pairs = terms.createBooleanQuery("text", bounded);
        Query chars = terms.createBooleanQuery("chars", bounded);
        if (pairs != null) builder.add(pairs, BooleanClause.Occur.SHOULD);
        if (chars != null) builder.add(new BoostQuery(chars, 0.2f), BooleanClause.Occur.SHOULD);
        if (!codes.isEmpty()) {
            var exact = new TermInSetQuery("code", codes.stream().map(BytesRef::new).toList());
            builder.add(exact, BooleanClause.Occur.MUST);
        }
        var query = builder.build();
        if (query.clauses().isEmpty()) return List.of();
        // The reader is pinned to the same version set as this request's SQL snapshot.
        try (var dir = FSDirectory.open(root.resolve(library.toString()));
                var reader = snapshot(dir, library, versions)) {
            var searcher = new IndexSearcher(reader);
            searcher.setSimilarity(new BM25Similarity());
            var fields = reader.storedFields();
            var result = new ArrayList<ScoredChunk>();
            for (var hit : searcher.search(query, limit, ORDER, true).scoreDocs) {
                result.add(
                        new ScoredChunk(
                                UUID.fromString(fields.document(hit.doc).get("id")), hit.score));
            }
            return result;
        } catch (IOException e) {
            throw new UncheckedIOException("无法读取知识库关键词索引", e);
        }
    }

    private DirectoryReader snapshot(Directory dir, UUID library, List<UUID> versions)
            throws IOException {
        synchronized (locks[Math.floorMod(library.hashCode(), locks.length)]) {
            var wanted = new HashMap<String, String>();
            versions.forEach(v -> wanted.put(v.toString(), ""));
            Set<String> current = Set.of();
            if (DirectoryReader.indexExists(dir)) {
                var reader = DirectoryReader.open(dir);
                current = reader.getIndexCommit().getUserData().keySet();
                if (current.equals(wanted.keySet())) return reader;
                reader.close();
            }
            // Commit the version manifest and additions/deletions atomically. A failed update
            // leaves the previous commit intact and will be retried on the next search.
            try (var writer =
                    new IndexWriter(dir, new IndexWriterConfig(analyzer).setCommitOnClose(false))) {
                for (String version : current) {
                    if (!wanted.containsKey(version))
                        writer.deleteDocuments(new Term("version", version));
                }
                for (UUID version : versions) {
                    if (!current.contains(version.toString())) addVersion(writer, version);
                }
                writer.setLiveCommitData(wanted.entrySet());
                writer.commit();
            }
            return DirectoryReader.open(dir);
        }
    }

    private void addVersion(IndexWriter writer, UUID version) {
        db.query(
                conn -> {
                    var stmt =
                            conn.prepareStatement(
                                    "SELECT id,heading,body FROM groundedrun.chunk WHERE"
                                        + " version_id=? ORDER BY ordinal");
                    stmt.setObject(1, version);
                    stmt.setFetchSize(256);
                    return stmt;
                },
                rs -> {
                    String id = rs.getString("id");
                    String text = rs.getString("heading") + "\n" + rs.getString("body");
                    var doc = new Document();
                    doc.add(new StringField("version", version.toString(), Field.Store.NO));
                    doc.add(new StringField("id", id, Field.Store.YES));
                    doc.add(new SortedDocValuesField("id", new BytesRef(id)));
                    doc.add(new TextField("text", text, Field.Store.NO));
                    doc.add(new TextField("chars", text, Field.Store.NO));
                    codes(text)
                            .forEach(
                                    code -> doc.add(new StringField("code", code, Field.Store.NO)));
                    try {
                        writer.addDocument(doc);
                    } catch (IOException e) {
                        throw new UncheckedIOException("无法写入知识库关键词索引", e);
                    }
                });
    }
}
