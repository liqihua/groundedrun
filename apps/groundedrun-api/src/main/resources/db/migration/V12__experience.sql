-- A source is a lead for human review, never evidence for a future answer.
CREATE VIEW groundedrun.experience_source AS
SELECT r.library_id,r.username,r.id AS run_id,r.question,
       CASE r.rating WHEN 'helpful' THEN 'helpful' ELSE 'correction' END AS kind,
       r.feedback_at AS occurred_at,r.chunk_id,r.reason,r.correction,r.heading,
       NULL::uuid AS compared_id,NULL::text AS strategy,NULL::text AS compared_strategy
FROM groundedrun.personal_run r
WHERE r.rating='helpful' OR (r.rating='unhelpful' AND (r.correction<>'' OR r.chunk_id IS NOT NULL))
UNION ALL
-- Distinguish an actual second tool search from parallel first-pass query rewrites.
SELECT r.library_id,r.username,r.id,r.question,'supplement',r.finished_at,
       NULL,NULL,NULL,NULL,NULL,NULL,NULL
FROM groundedrun.personal_run r
WHERE r.status='completed' AND r.rating IS DISTINCT FROM 'unhelpful'
  AND EXISTS (
    SELECT 1 FROM groundedrun.run_span p
    JOIN groundedrun.chat_search s ON s.run_id=p.run_id AND s.step=p.step
    CROSS JOIN LATERAL jsonb_array_elements(s.hits) h
    CROSS JOIN LATERAL jsonb_array_elements(r.citations) c
    WHERE p.run_id=r.id AND p.stage='searchKnowledge' AND p.status='ok' AND p.step>1
      AND (h->>'number')::int>0 AND h->'source'->>'chunkId'=c->'source'->>'chunkId'
      AND NOT EXISTS (
        SELECT 1 FROM groundedrun.chat_search before_tool
        CROSS JOIN LATERAL jsonb_array_elements(before_tool.hits) prior
        WHERE before_tool.run_id=r.id AND before_tool.step<p.step AND (prior->>'number')::int>0
      )
  )
UNION ALL
-- Pair each successful run with one failed assertion on the exact same pinned case.
-- Provider errors and fallbacks are not comparable strategies.
SELECT w.library_id,w.username,w.run_id,w.payload->>'question','evaluation',j.finished_at,
       NULL,NULL,NULL,NULL,l.run_id,w.strategy,l.strategy
FROM groundedrun.visible_result w
JOIN groundedrun.evaluation_job j ON j.id=w.job_id AND j.status='completed'
JOIN LATERAL (
    SELECT v.run_id,v.strategy FROM groundedrun.visible_result v
    WHERE v.job_id=w.job_id AND v.case_id=w.case_id AND v.strategy<>w.strategy
      AND v.score->>'status' IN ('completed','insufficient')
      AND v.score @> '{"passed":false,"fallback":false}'
    ORDER BY v.position LIMIT 1
) l ON true
WHERE w.score->>'status' IN ('completed','insufficient')
  AND w.score @> '{"passed":true,"fallback":false}';

CREATE TABLE groundedrun.experience (
    id uuid PRIMARY KEY,
    library_id uuid NOT NULL REFERENCES groundedrun.library,
    username text NOT NULL REFERENCES groundedrun.account,
    kind text NOT NULL CHECK (kind IN ('manual','helpful','correction','supplement','evaluation')),
    run_id uuid REFERENCES groundedrun.chat_run,
    compared_id uuid REFERENCES groundedrun.chat_run,
    origin_chunk uuid REFERENCES groundedrun.chunk,
    origin jsonb,
    model text,
    version integer NOT NULL DEFAULT 1,
    deleted_at timestamptz,
    CHECK ((kind='manual') = (run_id IS NULL)),
    CHECK ((kind='evaluation') = (compared_id IS NOT NULL))
);
CREATE UNIQUE INDEX experience_unique_source ON groundedrun.experience(run_id,kind) WHERE deleted_at IS NULL;
CREATE INDEX experience_owner ON groundedrun.experience(library_id,username) WHERE deleted_at IS NULL;

-- Review decisions also advance the version. A stale browser can never approve a later edit.
CREATE TABLE groundedrun.experience_revision (
    experience_id uuid NOT NULL REFERENCES groundedrun.experience,
    version integer NOT NULL,
    content jsonb NOT NULL,
    state text NOT NULL CHECK (state IN ('pending','enabled','disabled')),
    action text NOT NULL CHECK (action IN ('create','edit','approve','disable','submit','restore')),
    actor text NOT NULL REFERENCES groundedrun.account,
    note text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(experience_id,version)
);

-- Keep immutable provenance even after feedback is edited or removed. Recheck both
-- sides of a comparison and the original correction independently of today's feedback.
CREATE VIEW groundedrun.visible_experience AS
SELECT e.* FROM groundedrun.experience e
WHERE e.deleted_at IS NULL AND (
    e.kind='manual' OR
    (e.kind<>'evaluation' AND EXISTS (
        SELECT 1 FROM groundedrun.personal_run r
        WHERE r.id=e.run_id AND r.library_id=e.library_id AND r.username=e.username
    )) OR
    (e.kind='evaluation' AND EXISTS (
        SELECT 1 FROM groundedrun.visible_result w
        JOIN groundedrun.visible_result l ON l.job_id=w.job_id AND l.case_id=w.case_id
        WHERE w.run_id=e.run_id AND l.run_id=e.compared_id
          AND w.library_id=e.library_id AND w.username=e.username
    ))
) AND (e.origin_chunk IS NULL OR EXISTS (
    SELECT 1 FROM groundedrun.chunk c
    JOIN groundedrun.document_version v ON v.id=c.version_id
    JOIN groundedrun.readable_document d ON d.id=v.document_id
    WHERE c.id=e.origin_chunk AND d.library_id=e.library_id
));
