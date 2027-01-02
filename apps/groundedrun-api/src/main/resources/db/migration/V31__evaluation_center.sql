-- Scores from V11 remain readable. Only store evidence observations actually measured at execution.
CREATE TABLE groundedrun.evaluation_proof (
    job_id uuid NOT NULL,
    position integer NOT NULL,
    proof jsonb NOT NULL,
    PRIMARY KEY (job_id, position),
    FOREIGN KEY (job_id, position) REFERENCES groundedrun.evaluation_result
);

-- Revisions are append-only. Support is judged for each emitted reference, not a keyword in the answer.
CREATE TABLE groundedrun.evaluation_review (
    job_id uuid NOT NULL,
    position integer NOT NULL,
    revision integer NOT NULL CHECK (revision > 0),
    correct boolean NOT NULL,
    supported jsonb NOT NULL,
    note text NOT NULL,
    reviewed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (job_id, position, revision),
    FOREIGN KEY (job_id, position) REFERENCES groundedrun.evaluation_result
);

ALTER TABLE groundedrun.agent_run ADD COLUMN evaluation boolean NOT NULL DEFAULT false;
CREATE TABLE groundedrun.evaluation_agent_case (
    job_id uuid NOT NULL REFERENCES groundedrun.evaluation_job,
    position integer NOT NULL,
    sample integer NOT NULL,
    strategy text NOT NULL CHECK (strategy IN ('auto','economy')),
    payload jsonb NOT NULL,
    run_id uuid UNIQUE REFERENCES groundedrun.agent_run,
    grade jsonb,
    PRIMARY KEY (job_id, position),
    UNIQUE (job_id, sample, strategy),
    CHECK ((run_id IS NULL) = (grade IS NULL))
);

-- Exclude benchmark traffic from personal operational totals. Its calls remain in the billing ledger.
CREATE OR REPLACE VIEW groundedrun.trace_run AS
SELECT r.id,r.library_id,r.username,'RAG'::text AS kind,r.status,r.created_at AS started_at,r.finished_at,
       r.duration_ms,r.first_token_ms,r.model,r.search_mode AS mode,NULL::text AS route_reason,
       NULL::text AS budget_reason,NULL::text AS clarification_reason,NULL::uuid AS parent_run_id,
       NULL::uuid AS app_id,NULL::int AS app_version,NULL::boolean AS app_debug,
       r.input_tokens IS NOT NULL OR r.output_tokens IS NOT NULL AS reported
FROM groundedrun.personal_run r
UNION ALL
SELECT a.id,a.library_id,a.username,'AGENT',a.status,a.started_at,a.finished_at,
       greatest(0,extract(epoch FROM (a.finished_at-a.started_at))*1000)::double precision,NULL,
       a.model,coalesce(a.execution_mode,a.mode),a.route_reason,a.budget_reason,a.clarification_reason,
       a.parent_run_id,a.app_id,a.app_version,a.app_debug,coalesce(a.model_calls,0)>0
FROM groundedrun.agent_run a WHERE NOT a.evaluation;
