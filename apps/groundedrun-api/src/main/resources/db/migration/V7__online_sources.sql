CREATE TABLE groundedrun.knowledge_source (
    id uuid PRIMARY KEY,
    library_id uuid NOT NULL REFERENCES groundedrun.library,
    kind text NOT NULL CHECK (kind IN ('github', 'yuque')),
    name text NOT NULL,
    repository text NOT NULL,
    path text NOT NULL DEFAULT '',
    encrypted_token bytea,
    enabled boolean NOT NULL,
    interval_minutes integer NOT NULL CHECK (interval_minutes BETWEEN 0 AND 10080),
    next_run_at timestamptz,
    UNIQUE (library_id, id),
    UNIQUE (library_id, kind, repository, path)
);

ALTER TABLE groundedrun.document
    ADD COLUMN source_ref uuid,
    ADD COLUMN remote_revision text,
    ADD COLUMN source_blocked boolean NOT NULL DEFAULT false,
    ADD FOREIGN KEY (library_id, source_ref) REFERENCES groundedrun.knowledge_source(library_id, id),
    DROP CONSTRAINT document_library_id_source_type_source_id_key;
CREATE UNIQUE INDEX upload_identity ON groundedrun.document(library_id, source_type, source_id)
    WHERE source_ref IS NULL;
CREATE UNIQUE INDEX online_identity ON groundedrun.document(source_ref, source_id)
    WHERE source_ref IS NOT NULL;

CREATE TABLE groundedrun.source_run (
    id uuid PRIMARY KEY,
    source_ref uuid NOT NULL REFERENCES groundedrun.knowledge_source,
    trigger_type text NOT NULL CHECK (trigger_type IN ('manual','scheduled','retry','recovery')),
    requested_by text REFERENCES groundedrun.account,
    status text NOT NULL DEFAULT 'queued' CHECK (status IN ('queued','running','success','failed')),
    created_at timestamptz NOT NULL DEFAULT now(),
    heartbeat timestamptz,
    finished_at timestamptz,
    added integer NOT NULL DEFAULT 0,
    updated integer NOT NULL DEFAULT 0,
    skipped integer NOT NULL DEFAULT 0,
    hidden integer NOT NULL DEFAULT 0,
    failures integer NOT NULL DEFAULT 0,
    error text
);
CREATE UNIQUE INDEX one_source_run ON groundedrun.source_run(source_ref)
    WHERE status IN ('queued','running');
CREATE INDEX source_history ON groundedrun.source_run(source_ref, created_at DESC);

-- Manual withdrawal preserves historical access. Upstream loss of access also hides stored excerpts.
CREATE VIEW groundedrun.readable_document AS
    SELECT * FROM groundedrun.document WHERE NOT source_blocked;
CREATE VIEW groundedrun.readable_chat_run AS
    SELECT r.* FROM groundedrun.chat_run r
    WHERE NOT EXISTS (
        SELECT 1 FROM groundedrun.chat_search s
        CROSS JOIN LATERAL jsonb_array_elements(s.hits) h
        JOIN groundedrun.document d ON d.id=(h->'source'->>'documentId')::uuid
        WHERE s.run_id=r.id AND d.source_blocked
    ) AND NOT EXISTS (
        SELECT 1 FROM jsonb_array_elements(r.citations) c
        JOIN groundedrun.document d ON d.id=(c->'source'->>'documentId')::uuid
        WHERE d.source_blocked
    );
