-- The null local model follows the existing deployment default until an administrator pins it.
CREATE TABLE groundedrun.workspace_model (
    workspace_id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    FOREIGN KEY (tenant_id,workspace_id) REFERENCES groundedrun.workspace(tenant_id,id),
    revision uuid NOT NULL DEFAULT gen_random_uuid(),
    provider text NOT NULL DEFAULT 'local',
    model text,
    enabled boolean NOT NULL DEFAULT true,
    input_price numeric(16,6) NOT NULL DEFAULT 0 CHECK (input_price>=0),
    output_price numeric(16,6) NOT NULL DEFAULT 0 CHECK (output_price>=0),
    call_limit bigint CHECK (call_limit>=0),
    token_limit bigint CHECK (token_limit>=0),
    cost_limit numeric(20,6) CHECK (cost_limit>=0)
);
INSERT INTO groundedrun.workspace_model(workspace_id,tenant_id) SELECT id,tenant_id FROM groundedrun.workspace;

CREATE FUNCTION groundedrun.initialize_model() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO groundedrun.workspace_model(workspace_id,tenant_id) VALUES(NEW.id,NEW.tenant_id);
    RETURN NULL;
END $$;
CREATE TRIGGER initialize_model AFTER INSERT ON groundedrun.workspace
    FOR EACH ROW EXECUTE FUNCTION groundedrun.initialize_model();

CREATE FUNCTION groundedrun.audit_model() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO groundedrun.management_audit
        (request_id,actor,tenant_id,workspace_id,action,target_type,target_id,previous_value,next_value,result)
    VALUES (coalesce(nullif(current_setting('groundedrun.audit_request',true),'')::uuid,gen_random_uuid()),
            nullif(current_setting('groundedrun.audit_actor',true),''),NEW.tenant_id,NEW.workspace_id,
            coalesce(nullif(current_setting('groundedrun.audit_action',true),''),'DATABASE'),
            'workspace_model',NEW.workspace_id,
            concat_ws(' / ',OLD.provider,coalesce(OLD.model,'default'),CASE WHEN OLD.enabled THEN 'ON' ELSE 'OFF' END,
                      OLD.input_price,OLD.output_price,coalesce(OLD.call_limit::text,'-'),
                      coalesce(OLD.token_limit::text,'-'),coalesce(OLD.cost_limit::text,'-')),
            concat_ws(' / ',NEW.provider,coalesce(NEW.model,'default'),CASE WHEN NEW.enabled THEN 'ON' ELSE 'OFF' END,
                      NEW.input_price,NEW.output_price,coalesce(NEW.call_limit::text,'-'),
                      coalesce(NEW.token_limit::text,'-'),coalesce(NEW.cost_limit::text,'-')), 'SUCCESS');
    RETURN NULL;
END $$;
CREATE TRIGGER audit_model AFTER UPDATE ON groundedrun.workspace_model
    FOR EACH ROW EXECUTE FUNCTION groundedrun.audit_model();

-- Immutable scope and price at admission. No messages, keys, raw errors or URLs.
CREATE TABLE groundedrun.model_usage (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    library_id uuid,
    username text,
    run_id uuid,
    revision uuid,
    kind text NOT NULL CHECK (kind IN ('CHAT','EMBEDDING')),
    purpose text NOT NULL,
    provider text NOT NULL,
    model text NOT NULL,
    started_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    finished_at timestamptz,
    status text NOT NULL CHECK (status IN ('RUNNING','COMPLETED','FAILED','CANCELLED','INTERRUPTED','BLOCKED')),
    reason text,
    input_price numeric(16,6) NOT NULL,
    output_price numeric(16,6) NOT NULL,
    input_tokens bigint CHECK (input_tokens>=0),
    output_tokens bigint CHECK (output_tokens>=0),
    cost numeric(28,12) GENERATED ALWAYS AS
        (CASE WHEN kind='EMBEDDING' THEN 0::numeric
              WHEN input_tokens IS NOT NULL AND output_tokens IS NOT NULL
              THEN (input_tokens*input_price+output_tokens*output_price)*0.000001 END) STORED,
    FOREIGN KEY (tenant_id,workspace_id) REFERENCES groundedrun.workspace(tenant_id,id),
    FOREIGN KEY (workspace_id,library_id) REFERENCES groundedrun.library(workspace_id,id)
);
CREATE INDEX usage_workspace_month ON groundedrun.model_usage(tenant_id,workspace_id,started_at DESC);
CREATE INDEX usage_running ON groundedrun.model_usage(started_at) WHERE status='RUNNING';
CREATE INDEX usage_run ON groundedrun.model_usage(run_id) WHERE run_id IS NOT NULL;
ALTER TABLE groundedrun.evaluation_job ADD COLUMN model_revision uuid;
UPDATE groundedrun.evaluation_job j SET model_revision=m.revision
    FROM groundedrun.evaluation_dataset d JOIN groundedrun.library l ON l.id=d.library_id
    JOIN groundedrun.workspace_model m ON m.workspace_id=l.workspace_id WHERE d.id=j.dataset_id
    AND j.status IN ('queued','running');
