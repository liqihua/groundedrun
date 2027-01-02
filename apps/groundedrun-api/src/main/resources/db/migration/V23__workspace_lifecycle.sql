-- Archival is reversible. Keep grants and originals, invalidate pre-archive continuations.
ALTER TABLE groundedrun.workspace
    ADD COLUMN archived boolean NOT NULL DEFAULT false,
    ADD COLUMN access_epoch uuid NOT NULL DEFAULT gen_random_uuid();

CREATE OR REPLACE VIEW groundedrun.active_library_member AS
    SELECT w.tenant_id,m.workspace_id,m.library_id,m.username,m.role,m.grant_id,t.access_epoch,
           w.access_epoch AS workspace_epoch
    FROM groundedrun.library_member m
    JOIN groundedrun.workspace w ON w.id=m.workspace_id AND NOT w.archived
    JOIN groundedrun.tenant t ON t.id=w.tenant_id AND t.active;
