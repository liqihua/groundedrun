CREATE TABLE groundedrun.mcp_server (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    provider text NOT NULL,
    binding text NOT NULL,
    enabled boolean NOT NULL DEFAULT true,
    revision uuid NOT NULL DEFAULT gen_random_uuid(),
    synced_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id,workspace_id) REFERENCES groundedrun.workspace(tenant_id,id),
    UNIQUE (workspace_id,id),
    UNIQUE (workspace_id,provider)
);
-- IDs are never reused. A changed definition gets a new callback name and no grants.
CREATE TABLE groundedrun.mcp_tool (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    workspace_id uuid NOT NULL,
    server_id uuid NOT NULL,
    name text NOT NULL,
    spec jsonb NOT NULL,
    FOREIGN KEY (workspace_id,server_id) REFERENCES groundedrun.mcp_server(workspace_id,id) ON DELETE CASCADE,
    UNIQUE (workspace_id,id),
    UNIQUE (server_id,name)
);
CREATE TABLE groundedrun.mcp_grant (
    tool_id uuid NOT NULL,
    tenant_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    library_id uuid NOT NULL,
    role text NOT NULL CHECK (role IN ('READER','EDITOR','OWNER')),
    grant_id uuid NOT NULL DEFAULT gen_random_uuid(),
    FOREIGN KEY (tenant_id,workspace_id) REFERENCES groundedrun.workspace(tenant_id,id),
    FOREIGN KEY (workspace_id,tool_id) REFERENCES groundedrun.mcp_tool(workspace_id,id) ON DELETE CASCADE,
    FOREIGN KEY (workspace_id,library_id) REFERENCES groundedrun.library(workspace_id,id),
    PRIMARY KEY (tool_id,library_id)
);
CREATE INDEX mcp_grant_scope ON groundedrun.mcp_grant(library_id,workspace_id);

-- No endpoint, credential, remote descriptions, tool arguments or responses in audit.
CREATE FUNCTION groundedrun.audit_mcp() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    prev text;
    following text;
    target text;
    lib uuid;
BEGIN
    IF TG_TABLE_NAME='mcp_grant' THEN
        lib := coalesce(NEW.library_id,OLD.library_id);
        target := coalesce(NEW.tool_id,OLD.tool_id);
        prev := OLD.role;
        following := NEW.role;
    ELSE
        target := coalesce(NEW.id,OLD.id);
        IF TG_OP<>'INSERT' THEN prev := OLD.provider||CASE WHEN OLD.enabled THEN ' / ON' ELSE ' / OFF' END; END IF;
        IF TG_OP<>'DELETE' THEN following := NEW.provider||CASE WHEN NEW.enabled THEN ' / ON' ELSE ' / OFF' END; END IF;
    END IF;
    INSERT INTO groundedrun.management_audit
        (request_id,actor,tenant_id,workspace_id,library_id,action,target_type,target_id,previous_value,next_value,result)
    VALUES (coalesce(nullif(current_setting('groundedrun.audit_request',true),'')::uuid,gen_random_uuid()),
            nullif(current_setting('groundedrun.audit_actor',true),''),coalesce(NEW.tenant_id,OLD.tenant_id),
            coalesce(NEW.workspace_id,OLD.workspace_id),lib,
            coalesce(nullif(current_setting('groundedrun.audit_action',true),''),'DATABASE'),
            TG_TABLE_NAME,target,prev,following,'SUCCESS');
    RETURN NULL;
END $$;
CREATE TRIGGER audit_mcp_server AFTER INSERT OR UPDATE OF enabled,synced_at OR DELETE ON groundedrun.mcp_server
    FOR EACH ROW EXECUTE FUNCTION groundedrun.audit_mcp();
CREATE TRIGGER audit_mcp_grant AFTER INSERT OR UPDATE OR DELETE ON groundedrun.mcp_grant
    FOR EACH ROW EXECUTE FUNCTION groundedrun.audit_mcp();
