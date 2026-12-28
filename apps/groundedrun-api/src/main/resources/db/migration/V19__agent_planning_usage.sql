ALTER TABLE groundedrun.agent_run
    DROP CONSTRAINT agent_run_execution_mode_check,
    ADD CONSTRAINT agent_run_execution_mode_check CHECK (execution_mode IN ('direct', 'react', 'clarify', 'planned')),
    ADD COLUMN planning_calls integer NOT NULL DEFAULT 0,
    ADD COLUMN planning_input_tokens bigint,
    ADD COLUMN planning_output_tokens bigint,
    ADD COLUMN planning_ms bigint,
    ADD COLUMN budget_reason text CHECK (budget_reason IN ('model_calls','input_tokens','total_tokens','timeout','missing_usage'));
