-- Draft and live use separate pointers. A release has its own ID even when rolling back to a prior version.
CREATE TABLE groundedrun.agent_app (
    id uuid PRIMARY KEY,
    library_id uuid NOT NULL REFERENCES groundedrun.library,
    revision uuid NOT NULL DEFAULT gen_random_uuid(),
    draft_version int NOT NULL DEFAULT 1 CHECK (draft_version > 0),
    publication uuid,
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (library_id,id)
);
CREATE INDEX agent_app_library ON groundedrun.agent_app(library_id,updated_at DESC);

CREATE TABLE groundedrun.agent_app_version (
    app_id uuid NOT NULL REFERENCES groundedrun.agent_app,
    version int NOT NULL CHECK (version > 0),
    definition jsonb NOT NULL CHECK (jsonb_typeof(definition)='object'),
    author text NOT NULL REFERENCES groundedrun.account,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (app_id,version)
);
CREATE TABLE groundedrun.agent_app_release (
    app_id uuid NOT NULL REFERENCES groundedrun.agent_app,
    id uuid NOT NULL DEFAULT gen_random_uuid(),
    version int,
    action text NOT NULL CHECK (action IN ('PUBLISH','ROLLBACK','OFFLINE')),
    actor text NOT NULL REFERENCES groundedrun.account,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (app_id,id),
    FOREIGN KEY (app_id,version) REFERENCES groundedrun.agent_app_version,
    CHECK ((action='OFFLINE') = (version IS NULL))
);
CREATE INDEX agent_app_release_history ON groundedrun.agent_app_release(app_id,created_at DESC);
ALTER TABLE groundedrun.agent_app
    ADD FOREIGN KEY (id,draft_version) REFERENCES groundedrun.agent_app_version DEFERRABLE INITIALLY DEFERRED,
    ADD FOREIGN KEY (id,publication) REFERENCES groundedrun.agent_app_release;

ALTER TABLE groundedrun.agent_run
    ADD COLUMN app_id uuid,
    ADD COLUMN app_version int,
    ADD COLUMN app_debug boolean,
    ADD COLUMN app_publication uuid,
    ADD FOREIGN KEY (library_id,app_id) REFERENCES groundedrun.agent_app(library_id,id),
    ADD FOREIGN KEY (app_id,app_version) REFERENCES groundedrun.agent_app_version,
    ADD FOREIGN KEY (app_id,app_publication) REFERENCES groundedrun.agent_app_release,
    ADD CHECK (num_nonnulls(app_id,app_version,app_debug) IN (0,3)
               AND (app_publication IS NOT NULL) = (app_debug IS FALSE));

CREATE FUNCTION groundedrun.protect_agent_history() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Agent versions and releases are append-only';
END $$;
CREATE TRIGGER protect_app_version BEFORE UPDATE OR DELETE OR TRUNCATE ON groundedrun.agent_app_version
    FOR EACH STATEMENT EXECUTE FUNCTION groundedrun.protect_agent_history();
CREATE TRIGGER protect_app_release BEFORE UPDATE OR DELETE OR TRUNCATE ON groundedrun.agent_app_release
    FOR EACH STATEMENT EXECUTE FUNCTION groundedrun.protect_agent_history();

-- Only identifiers and pointers enter tenant audit. Never copy the template, variables or task.
CREATE FUNCTION groundedrun.audit_agent_app() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO groundedrun.management_audit
        (request_id,actor,tenant_id,workspace_id,library_id,action,target_type,target_id,previous_value,next_value,result)
    SELECT coalesce(nullif(current_setting('groundedrun.audit_request',true),'')::uuid,gen_random_uuid()),
           nullif(current_setting('groundedrun.audit_actor',true),''),w.tenant_id,w.id,l.id,
           coalesce(nullif(current_setting('groundedrun.audit_action',true),''),'DATABASE'),'agent_app',NEW.id,
           CASE WHEN TG_OP='UPDATE' THEN 'draft v'||OLD.draft_version||' / '||coalesce('live v'||p.version,'offline') END,
           'draft v'||NEW.draft_version||' / '||coalesce('live v'||n.version,'offline'),'SUCCESS'
    FROM groundedrun.library l JOIN groundedrun.workspace w ON w.id=l.workspace_id
    LEFT JOIN groundedrun.agent_app_release p ON p.app_id=NEW.id AND p.id=OLD.publication
    LEFT JOIN groundedrun.agent_app_release n ON n.app_id=NEW.id AND n.id=NEW.publication
    WHERE l.id=NEW.library_id;
    RETURN NULL;
END $$;
CREATE TRIGGER audit_agent_app AFTER INSERT OR UPDATE ON groundedrun.agent_app
    FOR EACH ROW EXECUTE FUNCTION groundedrun.audit_agent_app();
