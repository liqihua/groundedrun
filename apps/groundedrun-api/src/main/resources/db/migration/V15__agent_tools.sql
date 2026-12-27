-- Settings are local to a library. An absent setting means the built-in default (enabled).
CREATE TABLE groundedrun.agent_tool_change (
    revision bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    library_id uuid NOT NULL REFERENCES groundedrun.library,
    tool text NOT NULL,
    enabled boolean NOT NULL,
    changed_by text NOT NULL REFERENCES groundedrun.account,
    changed_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX agent_tool_setting ON groundedrun.agent_tool_change(library_id,tool,revision DESC);

-- Persist operational metadata only. Historical audits must not reopen withdrawn source content.
CREATE TABLE groundedrun.agent_run (
    id uuid PRIMARY KEY,
    library_id uuid NOT NULL REFERENCES groundedrun.library,
    username text NOT NULL REFERENCES groundedrun.account,
    mode text NOT NULL CHECK (mode IN ('agent','manual')),
    status text NOT NULL DEFAULT 'running',
    started_at timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz
);
CREATE INDEX agent_run_scope ON groundedrun.agent_run(library_id,username,started_at DESC);

CREATE TABLE groundedrun.agent_tool_call (
    run_id uuid NOT NULL REFERENCES groundedrun.agent_run,
    sequence int NOT NULL,
    tool text NOT NULL,
    status text NOT NULL,
    duration_ms bigint NOT NULL,
    result_count int NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (run_id,sequence)
);
