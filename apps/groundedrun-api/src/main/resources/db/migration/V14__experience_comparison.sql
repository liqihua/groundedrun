-- A null threshold identifies an ordinary strategy evaluation, including pre-V14 jobs.
ALTER TABLE groundedrun.evaluation_job ADD COLUMN experience_threshold double precision
    CHECK (experience_threshold BETWEEN 0 AND 1);
ALTER TABLE groundedrun.evaluation_result ADD COLUMN assisted boolean NOT NULL DEFAULT false;
CREATE UNIQUE INDEX evaluation_pair ON groundedrun.evaluation_result(job_id,case_id,strategy,assisted);

-- Keep the identity of each tested revision without retaining its vector or bypassing live permissions.
CREATE TABLE groundedrun.evaluation_experience (
    job_id uuid NOT NULL REFERENCES groundedrun.evaluation_job,
    experience_id uuid NOT NULL,
    version integer NOT NULL,
    vector_id uuid NOT NULL,
    PRIMARY KEY(job_id,experience_id),
    FOREIGN KEY(experience_id,version) REFERENCES groundedrun.experience_revision
);
CREATE UNIQUE INDEX evaluation_vector ON groundedrun.evaluation_experience(job_id,vector_id);

-- PostgreSQL expands the old e.* when the view is first created. Append the arm at the end.
CREATE OR REPLACE VIEW groundedrun.visible_result AS
    SELECT e.job_id,e.position,e.case_id,e.strategy,e.run_id,e.score,
           c.payload,c.library_id,c.username,e.assisted
    FROM groundedrun.evaluation_result e JOIN groundedrun.visible_case c ON c.id=e.case_id
    WHERE e.run_id IS NULL OR EXISTS (
        SELECT 1 FROM groundedrun.readable_chat_run r WHERE r.id=e.run_id
    );
