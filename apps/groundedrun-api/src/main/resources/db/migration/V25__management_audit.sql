-- Retain history independently of membership lifetimes. Never persist a whole request or row.
CREATE TABLE groundedrun.management_audit (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    request_id uuid NOT NULL,
    actor text,
    tenant_id uuid,
    workspace_id uuid,
    library_id uuid,
    action text NOT NULL,
    target_type text NOT NULL,
    target_id text,
    previous_value text,
    next_value text,
    result text NOT NULL CHECK (result IN ('SUCCESS','DENIED','FAILED')),
    error_status integer,
    CHECK ((result='SUCCESS') = (error_status IS NULL)),
    CHECK (workspace_id IS NULL OR tenant_id IS NOT NULL),
    CHECK (library_id IS NULL OR workspace_id IS NOT NULL)
);
CREATE INDEX audit_tenant_page ON groundedrun.management_audit(tenant_id,occurred_at DESC,id DESC);
CREATE INDEX audit_workspace_page ON groundedrun.management_audit(tenant_id,workspace_id,occurred_at DESC,id DESC);
CREATE INDEX audit_request ON groundedrun.management_audit(request_id);
CREATE INDEX audit_platform_page ON groundedrun.management_audit(occurred_at DESC,id DESC)
    WHERE tenant_id IS NULL OR action IN ('TENANT_CREATE','TENANT_STATE','TENANT_DELEGATE');

-- Per-row AFTER triggers also observe FK cascades, legacy invitations and both sides of a transfer.
-- Only database changes outside an HTTP request have no application actor.
CREATE FUNCTION groundedrun.audit_change() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    t uuid;
    w uuid;
    l uuid;
    target text;
    previous text;
    following text;
    action_name text := coalesce(nullif(current_setting('groundedrun.audit_action',true),''),'DATABASE');
    request uuid := coalesce(nullif(current_setting('groundedrun.audit_request',true),'')::uuid,gen_random_uuid());
    actor_name text := nullif(current_setting('groundedrun.audit_actor',true),'');
BEGIN
    CASE TG_TABLE_NAME
        WHEN 'platform_admin' THEN
            target := coalesce(NEW.username,OLD.username);
            IF TG_OP <> 'INSERT' THEN previous := 'PLATFORM_ADMIN'; END IF;
            IF TG_OP <> 'DELETE' THEN following := 'PLATFORM_ADMIN'; END IF;
        WHEN 'tenant' THEN
            t := NEW.id;
            target := t;
            IF TG_OP <> 'INSERT' THEN previous := CASE WHEN OLD.active THEN 'ACTIVE' ELSE 'INACTIVE' END; END IF;
            following := CASE WHEN NEW.active THEN 'ACTIVE' ELSE 'INACTIVE' END;
        WHEN 'workspace' THEN
            t := NEW.tenant_id;
            w := NEW.id;
            target := w;
            IF TG_OP <> 'INSERT' THEN previous := CASE WHEN OLD.archived THEN 'ARCHIVED' ELSE 'ACTIVE' END; END IF;
            following := CASE WHEN NEW.archived THEN 'ARCHIVED' ELSE 'ACTIVE' END;
        WHEN 'library' THEN
            w := NEW.workspace_id;
            l := NEW.id;
            target := l;
        WHEN 'tenant_member', 'workspace_member', 'library_member' THEN
            target := coalesce(NEW.username,OLD.username);
            previous := OLD.role;
            following := NEW.role;
            IF TG_TABLE_NAME <> 'library_member' THEN t := coalesce(NEW.tenant_id,OLD.tenant_id); END IF;
            IF TG_TABLE_NAME <> 'tenant_member' THEN w := coalesce(NEW.workspace_id,OLD.workspace_id); END IF;
            IF TG_TABLE_NAME = 'library_member' THEN l := coalesce(NEW.library_id,OLD.library_id); END IF;
        WHEN 'agent_tool_change' THEN
            l := NEW.library_id;
            SELECT workspace_id INTO STRICT w FROM groundedrun.library WHERE id=l;
            target := NEW.tool;
            previous := CASE WHEN coalesce((SELECT enabled FROM groundedrun.agent_tool_change
                WHERE library_id=l AND tool=NEW.tool AND revision<NEW.revision
                ORDER BY revision DESC LIMIT 1),true) THEN 'ENABLED' ELSE 'DISABLED' END;
            following := CASE WHEN NEW.enabled THEN 'ENABLED' ELSE 'DISABLED' END;
    END CASE;
    IF t IS NULL AND w IS NOT NULL THEN
        SELECT tenant_id INTO STRICT t FROM groundedrun.workspace WHERE id=w;
    END IF;
    INSERT INTO groundedrun.management_audit
        (request_id,actor,tenant_id,workspace_id,library_id,action,target_type,target_id,previous_value,next_value,result)
    VALUES (request,actor_name,t,w,l,action_name,TG_TABLE_NAME,target,previous,following,'SUCCESS');
    RETURN NULL;
END $$;

CREATE TRIGGER audit_tenant AFTER INSERT OR UPDATE OF active ON groundedrun.tenant
    FOR EACH ROW EXECUTE FUNCTION groundedrun.audit_change();
CREATE TRIGGER audit_workspace AFTER INSERT OR UPDATE OF name,archived ON groundedrun.workspace
    FOR EACH ROW EXECUTE FUNCTION groundedrun.audit_change();
CREATE TRIGGER audit_library AFTER INSERT ON groundedrun.library
    FOR EACH ROW EXECUTE FUNCTION groundedrun.audit_change();
CREATE TRIGGER audit_tool AFTER INSERT ON groundedrun.agent_tool_change
    FOR EACH ROW EXECUTE FUNCTION groundedrun.audit_change();
DO $$
DECLARE rel text;
BEGIN
    FOREACH rel IN ARRAY ARRAY['platform_admin','tenant_member','workspace_member','library_member'] LOOP
        EXECUTE format('CREATE TRIGGER audit_members AFTER INSERT OR UPDATE OR DELETE ON groundedrun.%I
                        FOR EACH ROW EXECUTE FUNCTION groundedrun.audit_change()',rel);
    END LOOP;
END $$;

CREATE FUNCTION groundedrun.reject_audit_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Management audit is append-only';
END $$;
CREATE TRIGGER audit_append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON groundedrun.management_audit
    FOR EACH STATEMENT EXECUTE FUNCTION groundedrun.reject_audit_mutation();
