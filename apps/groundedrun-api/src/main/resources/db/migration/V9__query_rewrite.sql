-- Older turns and requests with query rewriting switched off keep a null plan.
ALTER TABLE groundedrun.chat_run ADD COLUMN rewrite jsonb;
