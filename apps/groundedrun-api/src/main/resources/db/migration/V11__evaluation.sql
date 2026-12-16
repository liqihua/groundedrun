ALTER TABLE groundedrun.chat_thread ADD COLUMN evaluation boolean NOT NULL DEFAULT false;

CREATE VIEW groundedrun.personal_run AS
    SELECT r.* FROM groundedrun.run_record r
    JOIN groundedrun.chat_thread t ON t.id=r.thread_id WHERE NOT t.evaluation;

CREATE TABLE groundedrun.evaluation_dataset (
    id uuid PRIMARY KEY,
    library_id uuid NOT NULL REFERENCES groundedrun.library,
    username text NOT NULL REFERENCES groundedrun.account,
    name text NOT NULL,
    archived boolean NOT NULL DEFAULT false,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX datasets_owner ON groundedrun.evaluation_dataset(library_id,username,created_at DESC);

-- Editing creates a new row. A job always points at the exact revisions it was given.
CREATE TABLE groundedrun.evaluation_case (
    id uuid PRIMARY KEY,
    dataset_id uuid NOT NULL REFERENCES groundedrun.evaluation_dataset,
    payload jsonb NOT NULL,
    origin_run uuid REFERENCES groundedrun.chat_run,
    origin_chunk uuid REFERENCES groundedrun.chunk,
    archived boolean NOT NULL DEFAULT false,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX dataset_cases ON groundedrun.evaluation_case(dataset_id,archived,created_at);

CREATE TABLE groundedrun.evaluation_job (
    id uuid PRIMARY KEY,
    dataset_id uuid NOT NULL REFERENCES groundedrun.evaluation_dataset,
    name text NOT NULL,
    strategies text NOT NULL,
    backend text NOT NULL,
    corpus text NOT NULL,
    model text NOT NULL,
    total integer NOT NULL,
    status text NOT NULL DEFAULT 'queued' CHECK(status IN ('queued','running','completed','cancelled','failed')),
    message text,
    created_at timestamptz NOT NULL DEFAULT now(),
    heartbeat timestamptz,
    finished_at timestamptz
);
CREATE INDEX dataset_jobs ON groundedrun.evaluation_job(dataset_id,created_at DESC);
CREATE UNIQUE INDEX one_active_evaluation ON groundedrun.evaluation_job(dataset_id) WHERE status IN ('queued','running');

CREATE TABLE groundedrun.evaluation_result (
    job_id uuid NOT NULL REFERENCES groundedrun.evaluation_job,
    position integer NOT NULL,
    case_id uuid NOT NULL REFERENCES groundedrun.evaluation_case,
    strategy text NOT NULL,
    run_id uuid UNIQUE REFERENCES groundedrun.chat_run,
    score jsonb,
    PRIMARY KEY(job_id,position)
);

-- A reviewed correction is a snapshot. Recheck its original source even if the
-- feedback is later edited or withdrawn. Upstream revocation also hides old scores.
CREATE VIEW groundedrun.visible_case AS
    SELECT c.*, d.library_id, d.username FROM groundedrun.evaluation_case c
    JOIN groundedrun.evaluation_dataset d ON d.id=c.dataset_id
    WHERE (c.origin_run IS NULL OR EXISTS (
        SELECT 1 FROM groundedrun.personal_run r
        WHERE r.id=c.origin_run AND r.library_id=d.library_id AND r.username=d.username))
    AND NOT EXISTS (
        SELECT 1 FROM (
            SELECT value::uuid AS id FROM jsonb_array_elements_text(c.payload->'expectedChunkIds')
            UNION ALL SELECT c.origin_chunk WHERE c.origin_chunk IS NOT NULL
        ) expected
        LEFT JOIN groundedrun.chunk x ON x.id=expected.id
        LEFT JOIN groundedrun.document_version v ON v.id=x.version_id
        LEFT JOIN groundedrun.readable_document doc ON doc.id=v.document_id AND doc.library_id=d.library_id
        WHERE doc.id IS NULL
    );

CREATE VIEW groundedrun.visible_result AS
    SELECT e.*, c.payload, c.library_id, c.username
    FROM groundedrun.evaluation_result e JOIN groundedrun.visible_case c ON c.id=e.case_id
    WHERE e.run_id IS NULL OR EXISTS (
        SELECT 1 FROM groundedrun.readable_chat_run r WHERE r.id=e.run_id
    );
