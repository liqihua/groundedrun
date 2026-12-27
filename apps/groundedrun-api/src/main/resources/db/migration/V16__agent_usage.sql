-- Null counters identify pre-migration runs and direct invocations without a model.
ALTER TABLE groundedrun.agent_run
    ADD COLUMN model text,
    ADD COLUMN model_calls integer,
    ADD COLUMN requested_calls integer,
    ADD COLUMN metered_calls integer,
    ADD COLUMN input_tokens bigint,
    ADD COLUMN output_tokens bigint;
