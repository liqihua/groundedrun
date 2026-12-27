ALTER TABLE groundedrun.experience_revision ADD COLUMN expires_at timestamptz;

-- Vector IDs are immutable per revision and backend, independent of document chunk IDs.
CREATE TABLE groundedrun.experience_index (
    vector_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    experience_id uuid NOT NULL,
    version integer NOT NULL,
    backend text NOT NULL CHECK (backend IN ('pgvector','milvus')),
    state text NOT NULL DEFAULT 'pending' CHECK (state IN ('pending','ready','failed')),
    retry_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (experience_id,version,backend),
    FOREIGN KEY (experience_id,version) REFERENCES groundedrun.experience_revision
);
CREATE INDEX experience_queue ON groundedrun.experience_index(state,retry_at);
DO $$
BEGIN
    IF to_regtype('public.vector') IS NOT NULL THEN
        CREATE TABLE IF NOT EXISTS groundedrun.experience_vector (
            vector_id uuid PRIMARY KEY REFERENCES groundedrun.experience_index(vector_id) ON DELETE CASCADE,
            embedding public.vector(512) NOT NULL
        );
    END IF;
END $$;

CREATE TABLE groundedrun.experience_use (
    run_id uuid NOT NULL REFERENCES groundedrun.chat_run,
    experience_id uuid NOT NULL,
    version integer NOT NULL,
    backend text NOT NULL,
    score double precision NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY(run_id,experience_id),
    FOREIGN KEY(experience_id,version) REFERENCES groundedrun.experience_revision
);
CREATE INDEX experience_usage ON groundedrun.experience_use(experience_id,version);

-- Track upstream documents separately from evidence. These dependencies never get citation numbers.
CREATE TABLE groundedrun.experience_run_document (
    run_id uuid NOT NULL REFERENCES groundedrun.chat_run,
    document_id uuid NOT NULL REFERENCES groundedrun.document,
    PRIMARY KEY(run_id,document_id)
);
CREATE OR REPLACE VIEW groundedrun.readable_chat_run AS
    SELECT r.id,r.thread_id,r.question,r.model,r.status,r.answer,r.citations,r.created_at,r.finished_at
    FROM groundedrun.chat_run r
    WHERE NOT EXISTS (
        SELECT 1 FROM groundedrun.chat_search s
        CROSS JOIN LATERAL jsonb_array_elements(s.hits) h
        JOIN groundedrun.document d ON d.id=(h->'source'->>'documentId')::uuid
        WHERE s.run_id=r.id AND d.source_blocked
    ) AND NOT EXISTS (
        SELECT 1 FROM jsonb_array_elements(r.citations) c
        JOIN groundedrun.document d ON d.id=(c->'source'->>'documentId')::uuid
        WHERE d.source_blocked
    ) AND NOT EXISTS (
        SELECT 1 FROM groundedrun.experience_run_document x
        JOIN groundedrun.document d ON d.id=x.document_id
        WHERE x.run_id=r.id AND d.source_blocked
    );

-- Include both evaluation runs, the case labels, the original feedback and dependencies
-- inherited from earlier experience-assisted turns, without recursively expanding the views.
CREATE FUNCTION groundedrun.experience_documents(item uuid) RETURNS TABLE(document_id uuid)
LANGUAGE sql STABLE AS $$
    WITH origin AS (
        SELECT * FROM groundedrun.experience WHERE id=item
    ), example AS (
        SELECT c.* FROM origin e JOIN groundedrun.evaluation_result r ON r.run_id=e.run_id
        JOIN groundedrun.evaluation_case c ON c.id=r.case_id
    ), runs AS (
        SELECT run_id FROM origin UNION SELECT compared_id FROM origin UNION SELECT origin_run FROM example
    ), chunks AS (
        SELECT origin_chunk FROM origin UNION SELECT origin_chunk FROM example
        UNION SELECT value::uuid FROM example, jsonb_array_elements_text(payload->'expectedChunkIds')
    )
    SELECT v.document_id FROM chunks a JOIN groundedrun.chunk c ON c.id=a.origin_chunk
    JOIN groundedrun.document_version v ON v.id=c.version_id
    UNION SELECT (h->'source'->>'documentId')::uuid FROM runs r
        JOIN groundedrun.chat_search s ON s.run_id=r.run_id CROSS JOIN LATERAL jsonb_array_elements(s.hits) h
    UNION SELECT (h->'source'->>'documentId')::uuid FROM runs r
        JOIN groundedrun.chat_run cr ON cr.id=r.run_id CROSS JOIN LATERAL jsonb_array_elements(cr.citations) h
    UNION SELECT x.document_id FROM runs r JOIN groundedrun.experience_run_document x ON x.run_id=r.run_id
$$;

CREATE VIEW groundedrun.recallable_experience AS
    SELECT e.id,e.version,e.library_id,e.username,r.content
    FROM groundedrun.visible_experience e
    JOIN groundedrun.library_member m ON m.library_id=e.library_id AND m.username=e.username
    JOIN groundedrun.experience_revision r ON r.experience_id=e.id AND r.version=e.version
    WHERE r.state='enabled' AND (r.expires_at IS NULL OR r.expires_at>now())
      AND NOT EXISTS (
        SELECT 1 FROM groundedrun.experience_documents(e.id) dep
        JOIN groundedrun.document d ON d.id=dep.document_id
        WHERE d.withdrawn_at IS NOT NULL OR d.source_blocked
      );
