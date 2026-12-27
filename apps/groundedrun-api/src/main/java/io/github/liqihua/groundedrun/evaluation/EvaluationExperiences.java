package io.github.liqihua.groundedrun.evaluation;

import io.github.liqihua.groundedrun.access.LibraryScope;
import io.github.liqihua.groundedrun.experience.ExperienceRecall;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
class EvaluationExperiences {
    private final JdbcTemplate db;
    private final ExperienceRecall recall;

    EvaluationExperiences(JdbcTemplate db, ExperienceRecall recall) {
        this.db = db;
        this.recall = recall;
    }

    double threshold() {
        return recall.threshold();
    }

    // Pin only independent, ready revisions. Use the original run, not editable experience text,
    // to recognize an example reused as training data. No case labels leave the scorer.
    void pin(UUID job, LibraryScope scope, String backend) {
        int count = db.update("""
                WITH samples AS (
                    SELECT DISTINCT c.dataset_id,c.origin_run,
                        lower(regexp_replace(c.payload->>'question','[[:space:][:punct:]，。！？]+','','g')) question
                    FROM groundedrun.evaluation_result r JOIN groundedrun.evaluation_case c ON c.id=r.case_id
                    WHERE r.job_id=?
                )
                INSERT INTO groundedrun.evaluation_experience(job_id,experience_id,version,vector_id)
                SELECT ?,x.id,x.version,i.vector_id FROM groundedrun.recallable_experience x
                JOIN groundedrun.experience e ON e.id=x.id
                JOIN groundedrun.experience_index i ON i.experience_id=x.id AND i.version=x.version
                LEFT JOIN groundedrun.chat_run origin ON origin.id=e.run_id
                LEFT JOIN groundedrun.evaluation_result prior ON prior.run_id=e.run_id
                LEFT JOIN groundedrun.evaluation_job prior_job ON prior_job.id=prior.job_id
                WHERE x.library_id=? AND x.username=? AND i.backend=? AND i.state='ready'
                  AND NOT EXISTS (
                    SELECT 1 FROM samples s WHERE s.dataset_id=prior_job.dataset_id OR s.origin_run=e.run_id
                       OR s.question=lower(regexp_replace(origin.question,'[[:space:][:punct:]，。！？]+','','g'))
                  )
                """, job, job, scope.library(), scope.username(), backend);
        if (count == 0) throw Examples.conflict("没有独立且可召回的经验，请先审核并等待索引就绪，或换用独立评测集");
    }

    boolean current(UUID job, LibraryScope scope, String backend, Double threshold) {
        if (threshold == null) return true;
        if (threshold != threshold()) return false;
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT NOT EXISTS (
                    SELECT 1 FROM groundedrun.evaluation_experience p
                    WHERE p.job_id=? AND NOT EXISTS (
                        SELECT 1 FROM groundedrun.recallable_experience r
                        JOIN groundedrun.experience_index i ON i.experience_id=r.id AND i.version=r.version
                        WHERE r.id=p.experience_id AND r.version=p.version AND i.vector_id=p.vector_id
                          AND r.library_id=? AND r.username=? AND i.backend=? AND i.state='ready'
                    )
                )
                """, Boolean.class, job, scope.library(), scope.username(), backend));
    }
}
