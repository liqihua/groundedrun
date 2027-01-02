-- A revoked grant must stay invalid even if a user immediately regains the former role.
CREATE FUNCTION groundedrun.rotate_grant() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.grant_id := gen_random_uuid();
    RETURN NEW;
END $$;
CREATE TRIGGER rotate_grant BEFORE UPDATE OF role ON groundedrun.library_member
    FOR EACH ROW WHEN (OLD.role IS DISTINCT FROM NEW.role) EXECUTE FUNCTION groundedrun.rotate_grant();

-- Only resource-owned operations (scheduled sync and system backfill) use an actorless scope.
CREATE VIEW groundedrun.active_library AS
    SELECT l.id AS library_id, w.id AS workspace_id, t.id AS tenant_id,
           jsonb_build_object('library',l.id,'tenant',t.id,'workspace',w.id,
                              'epoch',t.access_epoch,'workspaceEpoch',w.access_epoch) AS service_scope
    FROM groundedrun.library l
    JOIN groundedrun.workspace w ON w.id=l.workspace_id AND NOT w.archived
    JOIN groundedrun.tenant t ON t.id=w.tenant_id AND t.active;

ALTER TABLE groundedrun.document_version ADD COLUMN work_scope jsonb;
ALTER TABLE groundedrun.version_index ADD COLUMN work_scope jsonb,
    ADD COLUMN cleanup_pending boolean NOT NULL DEFAULT false, ADD COLUMN cleanup_after timestamptz NOT NULL DEFAULT now();
ALTER TABLE groundedrun.source_run ADD COLUMN work_scope jsonb;
ALTER TABLE groundedrun.evaluation_job ADD COLUMN work_scope jsonb;

-- Old queued work has no verifiable grant generation. Retain history, require an authorized retry.
UPDATE groundedrun.document_version SET parse_state='failed',parse_error='升级后需重新授权，请重试解析'
    WHERE parse_state='pending';
UPDATE groundedrun.version_index SET state='failed',error='升级后需重新授权，请重试索引',cleanup_pending=true
    WHERE state='pending';
UPDATE groundedrun.source_run SET status='failed',finished_at=now(),failures=failures+1,error='升级后请重新同步'
    WHERE status IN ('running','queued');
UPDATE groundedrun.evaluation_job SET status='failed',finished_at=now(),message='升级后请重新发起评测'
    WHERE status IN ('running','queued');

-- Orphaned content-addressed objects must only be removed when no version shares the key.
CREATE TABLE groundedrun.original_cleanup (
    id uuid PRIMARY KEY, backend text NOT NULL, bucket text, storage_key text NOT NULL,
    retry_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX original_cleanup_due ON groundedrun.original_cleanup(retry_at);
CREATE INDEX version_cleanup_due ON groundedrun.version_index(version_id) WHERE cleanup_pending;
CREATE OR REPLACE VIEW groundedrun.recallable_experience AS
    SELECT e.id,e.version,e.library_id,e.username,r.content
    FROM groundedrun.visible_experience e
    JOIN groundedrun.active_library_member m ON m.library_id=e.library_id AND m.username=e.username
    JOIN groundedrun.experience_revision r ON r.experience_id=e.id AND r.version=e.version
    WHERE r.state='enabled' AND (r.expires_at IS NULL OR r.expires_at>now())
      AND NOT EXISTS (
        SELECT 1 FROM groundedrun.experience_documents(e.id) dep
        JOIN groundedrun.document d ON d.id=dep.document_id
        WHERE d.withdrawn_at IS NOT NULL OR d.source_blocked
      );

ALTER TABLE groundedrun.experience_index ADD COLUMN work_scope jsonb,
    ADD COLUMN cleanup_pending boolean NOT NULL DEFAULT false;
UPDATE groundedrun.experience_index SET state='failed',cleanup_pending=true WHERE state='pending';
