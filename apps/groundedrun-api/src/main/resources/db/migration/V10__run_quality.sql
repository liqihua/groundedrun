ALTER TABLE groundedrun.chat_run
    ADD COLUMN prompt_version text,
    ADD COLUMN search_mode text,
    ADD COLUMN rewrite_enabled boolean,
    ADD COLUMN first_token_ms double precision,
    ADD COLUMN duration_ms double precision,
    ADD COLUMN input_tokens integer,
    ADD COLUMN output_tokens integer;

CREATE INDEX chat_run_recent ON groundedrun.chat_run(created_at DESC, id DESC);

CREATE TABLE groundedrun.run_span (
    run_id uuid NOT NULL REFERENCES groundedrun.chat_run ON DELETE CASCADE,
    sequence integer NOT NULL,
    stage text NOT NULL,
    start_ms double precision NOT NULL,
    duration_ms double precision NOT NULL,
    status text NOT NULL CHECK (status IN ('ok','skipped','fallback','failed','rejected')),
    summary text NOT NULL,
    step integer,
    argument text,
    input_tokens integer,
    output_tokens integer,
    PRIMARY KEY(run_id,sequence)
);

-- A turn has exactly one owner, identified through chat_thread.
CREATE TABLE groundedrun.chat_feedback (
    run_id uuid PRIMARY KEY REFERENCES groundedrun.chat_run ON DELETE CASCADE,
    rating text NOT NULL CHECK (rating IN ('helpful','unhelpful')),
    reason text CHECK (reason IN ('incorrect','citation','missed','incomplete','refusal','misunderstood','other')),
    correction text NOT NULL CHECK (length(correction) <= 4000),
    note text NOT NULL CHECK (length(note) <= 2000),
    chunk_id uuid REFERENCES groundedrun.chunk,
    updated_at timestamptz NOT NULL DEFAULT now(),
    CHECK ((rating='unhelpful') = (reason IS NOT NULL))
);

-- V7's visibility view deliberately retains its original columns. Keep its upstream
-- revocation checks and independently check any additional evidence chosen in feedback.
CREATE VIEW groundedrun.run_record AS
SELECT r.*, t.library_id, t.username, x.rewrite, x.prompt_version, x.search_mode, x.rewrite_enabled,
       x.first_token_ms, x.duration_ms, x.input_tokens, x.output_tokens,
       f.rating, f.reason, f.correction, f.note, f.updated_at AS feedback_at, f.chunk_id,
       f.document_id, f.document_name, f.version_id, f.version_number, f.ordinal, f.heading
FROM groundedrun.readable_chat_run r
JOIN groundedrun.chat_run x ON x.id=r.id
JOIN groundedrun.chat_thread t ON t.id=r.thread_id
LEFT JOIN (
    SELECT b.*, d.library_id AS source_library, d.id AS document_id, d.name AS document_name,
           v.id AS version_id, v.number AS version_number, c.ordinal, c.heading
    FROM groundedrun.chat_feedback b
    LEFT JOIN groundedrun.chunk c ON c.id=b.chunk_id
    LEFT JOIN groundedrun.document_version v ON v.id=c.version_id
    LEFT JOIN groundedrun.readable_document d ON d.id=v.document_id
) f ON f.run_id=r.id AND (f.chunk_id IS NULL OR f.source_library=t.library_id);
