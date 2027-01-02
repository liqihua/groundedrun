package io.github.liqihua.groundedrun.experience;

import io.github.liqihua.groundedrun.access.WorkAccess;
import io.github.liqihua.groundedrun.access.LibraryAccess;
import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.retrieval.ExperienceVectors;
import io.github.liqihua.groundedrun.retrieval.IndexCatalog;
import io.github.liqihua.groundedrun.retrieval.ScoredChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Predicate;

@Service
public class ExperienceRecall {
    private static final int MAX_HINT_CHARS = 400;
    private static final int MAX_HINTS = 2;
    private static final int CANDIDATES = 12;

    public record Hit(UUID id, int version, String name, String category, String guidance, double score, String backend) {
        public Hit {
            // Preview, deduplication, model input and the run trace must agree on the exact excerpt.
            if (guidance.codePointCount(0, guidance.length()) > MAX_HINT_CHARS) {
                guidance = guidance.substring(0, guidance.offsetByCodePoints(0, MAX_HINT_CHARS));
            }
        }
    }
    public record Result(String backend, String status, List<Hit> hits) {}

    private static final Logger log = LoggerFactory.getLogger(ExperienceRecall.class);
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final LibraryAccess access;
    private final IndexCatalog catalog;
    private final ExperienceVectors vectors;
    private final double threshold;
    private final WorkAccess work;

    ExperienceRecall(WorkAccess work, JdbcTemplate db, TransactionTemplate tx, ObjectMapper json, LibraryAccess access,
                     IndexCatalog catalog, ExperienceVectors vectors,
                     @Value("${groundedrun.experience.min-score:0.68}") double threshold) {
        this.work = work;
        this.db = db;
        this.tx = tx;
        this.json = json;
        this.access = access;
        this.catalog = catalog;
        this.vectors = vectors;
        if (!(threshold >= 0 && threshold <= 1)) throw new IllegalArgumentException("经验相似度阈值必须在 0 到 1 之间");
        this.threshold = threshold;
    }

    public double threshold() {
        return threshold;
    }

    public Result recall(LibraryScope scope, String question, UUID run) {
        return recall(scope, question, run, null, hint -> true);
    }

    public Result recall(LibraryScope scope, String question, UUID run, UUID evaluationJob, Predicate<Hit> applicable) {
        access.require(scope, LibraryAccess.Role.READER);
        String backend = catalog.active();
        try {
            // Pre-filter the vector query itself. A stale or forged vector hit also has to pass
            // the second visibility check before its text can reach the rewrite model.
            var allowed = db.queryForList("""
                    SELECT i.vector_id FROM groundedrun.recallable_experience r
                    LEFT JOIN groundedrun.experience_index i ON i.experience_id=r.id AND i.version=r.version
                        AND i.backend=? AND i.state='ready'
                    WHERE r.library_id=? AND r.username=?
                      AND (?::uuid IS NULL OR EXISTS (
                          SELECT 1 FROM groundedrun.evaluation_experience p
                          WHERE p.job_id=? AND p.vector_id=i.vector_id
                      ))
                    """, UUID.class, backend, scope.library(), scope.username(), evaluationJob, evaluationJob);
            boolean incomplete = allowed.removeIf(Objects::isNull);
            var ranked = vectors.search(backend, question, allowed, CANDIDATES, scope, run);
            return tx.execute(status -> {
                access.require(scope, LibraryAccess.Role.READER);
                if (!catalog.active().equals(backend)) return new Result(backend, "fallback", List.of());
                var hits = select(scope, backend, ranked);
                if (run != null && !hits.isEmpty()) {
                    // Only the chosen hint can affect usage statistics or add source dependencies.
                    hits = hits.stream().filter(applicable).limit(1).toList();
                    if (hits.isEmpty()) return new Result(backend, incomplete ? "incomplete" : "filtered", hits);
                    work.fence(scope, LibraryAccess.Role.READER);
                    register(run, hits);
                }
                if (!hits.isEmpty()) return new Result(backend, "hit", hits);
                return new Result(backend, incomplete ? "incomplete" : "empty", List.of());
            });
        } catch (RuntimeException failure) {
            if (failure instanceof ResponseStatusException denied) throw denied;
            log.warn("Experience recall unavailable on {} ({})", backend, failure.getClass().getSimpleName());
            return new Result(backend, "fallback", List.of());
        }
    }

    private List<Hit> select(LibraryScope scope, String backend, List<ScoredChunk> ranked) {
        var hits = new ArrayList<Hit>();
        var seen = new HashSet<String>();
        for (var match : ranked) {
            if (!Double.isFinite(match.score()) || match.score() < threshold) continue;
            var rows = db.query("""
                    SELECT r.id,r.version,r.content FROM groundedrun.recallable_experience r
                    JOIN groundedrun.experience_index i ON i.experience_id=r.id AND i.version=r.version
                    WHERE r.library_id=? AND r.username=? AND i.backend=? AND i.vector_id=? AND i.state='ready'
                    """, (rs, n) -> {
                var content = json.readValue(rs.getString(3), ExperienceStore.Content.class);
                return new Hit(rs.getObject(1, UUID.class), rs.getInt(2), content.name(), content.category(),
                        content.guidance(), match.score(), backend);
            }, scope.library(), scope.username(), backend, match.id());
            if (rows.isEmpty()) continue;
            Hit hit = rows.getFirst();
            String key = Normalizer.normalize(hit.guidance(), Normalizer.Form.NFKC)
                    .toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{P}]+", "");
            if (!key.isEmpty() && seen.add(key)) hits.add(hit);
            if (hits.size() == MAX_HINTS) break;
        }
        return List.copyOf(hits);
    }

    private void register(UUID run, List<Hit> hits) {
        for (var hit : hits) {
            db.update("""
                    INSERT INTO groundedrun.experience_use(run_id,experience_id,version,backend,score)
                    VALUES (?,?,?,?,?)
                    """, run, hit.id(), hit.version(), hit.backend(), hit.score());
            db.update("""
                    INSERT INTO groundedrun.experience_run_document(run_id,document_id)
                    SELECT ?,document_id FROM groundedrun.experience_documents(?) WHERE document_id IS NOT NULL
                    ON CONFLICT DO NOTHING
                    """, run, hit.id());
        }
    }

    public List<Hit> history(LibraryScope scope, UUID run) {
        return db.query("""
                SELECT u.*,r.content FROM groundedrun.experience_use u
                JOIN groundedrun.visible_experience e ON e.id=u.experience_id
                JOIN groundedrun.experience_revision r ON r.experience_id=e.id AND r.version=u.version
                WHERE u.run_id=? AND e.library_id=? AND e.username=? ORDER BY u.score DESC,u.experience_id
                """, (rs, n) -> {
            var content = json.readValue(rs.getString("content"), ExperienceStore.Content.class);
            return new Hit(rs.getObject("experience_id", UUID.class), rs.getInt("version"), content.name(),
                    content.category(), content.guidance(), rs.getDouble("score"), rs.getString("backend"));
        }, run, scope.library(), scope.username());
    }
}
