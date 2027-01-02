-- Same source visibility for short history and saved extracts. Never summarize answers.
CREATE VIEW groundedrun.memory_turn AS
SELECT r.id, r.thread_id, t.library_id, t.username, r.question, r.created_at,
       CASE WHEN NOT EXISTS (SELECT FROM groundedrun.run_span p WHERE p.run_id=r.id AND p.stage='memory')
            THEN left(r.answer,800) ELSE '' END AS prior_answer
FROM groundedrun.readable_chat_run r JOIN groundedrun.chat_thread t ON t.id=r.thread_id
WHERE NOT t.evaluation AND r.status IN ('completed','insufficient')
AND NOT EXISTS (
    SELECT FROM groundedrun.chat_search s CROSS JOIN LATERAL jsonb_array_elements(s.hits) h
    JOIN groundedrun.document d ON d.id=(h->'source'->>'documentId')::uuid
    WHERE s.run_id=r.id AND d.withdrawn_at IS NOT NULL
) AND NOT EXISTS (
    SELECT FROM groundedrun.experience_run_document x JOIN groundedrun.document d ON d.id=x.document_id
    WHERE x.run_id=r.id AND d.withdrawn_at IS NOT NULL
);

CREATE TABLE groundedrun.personal_memory (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    library_id uuid NOT NULL,
    username text NOT NULL,
    app_id uuid,
    publication uuid,
    thread_id uuid UNIQUE REFERENCES groundedrun.chat_thread(id) ON DELETE CASCADE,
    source_ids uuid[] NOT NULL DEFAULT '{}',
    kind text NOT NULL,
    title varchar(64) NOT NULL CHECK (btrim(title)<>''),
    body varchar(400) NOT NULL CHECK (btrim(body)<>''),
    enabled boolean NOT NULL DEFAULT true,
    revision uuid NOT NULL DEFAULT gen_random_uuid(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    expires_at timestamptz,
    embedding real[] NOT NULL,
    model text NOT NULL,
    CHECK ((app_id IS NULL) = (publication IS NULL)),
    CHECK ((kind='FACT' AND thread_id IS NULL AND cardinality(source_ids)=0)
        OR (kind='SUMMARY' AND app_id IS NULL AND thread_id IS NOT NULL AND cardinality(source_ids) BETWEEN 1 AND 12)),
    FOREIGN KEY (tenant_id,workspace_id) REFERENCES groundedrun.workspace(tenant_id,id),
    FOREIGN KEY (workspace_id,library_id) REFERENCES groundedrun.library(workspace_id,id),
    FOREIGN KEY (library_id,username) REFERENCES groundedrun.library_member(library_id,username) ON DELETE CASCADE,
    FOREIGN KEY (library_id,app_id) REFERENCES groundedrun.agent_app(library_id,id),
    FOREIGN KEY (app_id,publication) REFERENCES groundedrun.agent_app_release(app_id,id)
);
CREATE INDEX personal_memory_owner ON groundedrun.personal_memory(library_id,username,publication,updated_at DESC);
CREATE INDEX personal_memory_expiry ON groundedrun.personal_memory(expires_at) WHERE expires_at IS NOT NULL;
CREATE INDEX personal_memory_release ON groundedrun.personal_memory(app_id,publication) WHERE app_id IS NOT NULL;
