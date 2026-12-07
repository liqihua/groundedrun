CREATE TABLE groundedrun.chat_run (
    id uuid PRIMARY KEY,
    thread_id uuid NOT NULL,
    question text NOT NULL,
    model text NOT NULL,
    status text NOT NULL DEFAULT 'running' CHECK (status IN ('running','completed','insufficient','failed')),
    answer text NOT NULL DEFAULT '',
    citations jsonb NOT NULL DEFAULT '[]',
    created_at timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz
);
CREATE INDEX chat_thread_history ON groundedrun.chat_run(thread_id, created_at);
CREATE UNIQUE INDEX chat_one_active_turn ON groundedrun.chat_run(thread_id) WHERE status = 'running';

CREATE TABLE groundedrun.chat_search (
    run_id uuid NOT NULL REFERENCES groundedrun.chat_run(id),
    step integer NOT NULL,
    query text NOT NULL,
    hits jsonb NOT NULL DEFAULT '[]',
    created_at timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz,
    PRIMARY KEY (run_id, step)
);
