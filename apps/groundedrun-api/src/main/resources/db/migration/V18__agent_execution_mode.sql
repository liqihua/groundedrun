-- Historical runs and manually invoked tools keep NULL. No plan arguments are persisted.
ALTER TABLE groundedrun.agent_run ADD COLUMN execution_mode text
    CHECK (execution_mode IN ('direct', 'react', 'clarify'));
