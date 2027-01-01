-- Keep only operational facts. No task text, model messages or document identifiers.
ALTER TABLE groundedrun.agent_run
    ADD COLUMN route_reason text,
    ADD COLUMN clarification_reason text,
    ADD COLUMN max_model_calls integer CHECK (max_model_calls BETWEEN 0 AND 7),
    ADD COLUMN started_calls integer CHECK (started_calls >= 0 AND started_calls <= max_model_calls),
    ADD COLUMN max_input_tokens integer,
    ADD COLUMN max_total_tokens integer,
    ADD COLUMN timeout_ms integer,
    ADD COLUMN parent_run_id uuid UNIQUE REFERENCES groundedrun.agent_run(id),
    ADD COLUMN resume_choice text CHECK (resume_choice IN ('EACH','ANY_BOTH','ALL_BOTH','FIRST','SECOND','DOCUMENT')),
    ADD CHECK ((parent_run_id IS NULL) = (resume_choice IS NULL));

-- Plan step numbers include skipped work. Tool call sequence numbers do not.
CREATE TABLE groundedrun.agent_step_skip (
    run_id uuid NOT NULL REFERENCES groundedrun.agent_run(id),
    step_id integer NOT NULL CHECK (step_id BETWEEN 1 AND 6),
    tool text NOT NULL,
    target_index integer CHECK (target_index IN (1,2)),
    reason text NOT NULL CHECK (reason IN ('CONDITION_FALSE','UNKNOWN_STATE','WAITING_USER','PRIOR_FAILURE','BUDGET')),
    condition_label text,
    PRIMARY KEY (run_id,step_id)
);
