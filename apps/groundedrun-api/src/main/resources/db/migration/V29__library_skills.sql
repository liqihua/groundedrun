-- Packages are deliberately small. Original bytes and parsed instructions commit together.
CREATE TABLE groundedrun.skill (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    library_id uuid NOT NULL REFERENCES groundedrun.library,
    name text NOT NULL,
    active_version uuid,
    approved boolean NOT NULL DEFAULT true CHECK (approved),
    min_role text NOT NULL DEFAULT 'OWNER' CHECK (min_role IN ('OWNER','EDITOR','READER')),
    revision uuid NOT NULL DEFAULT gen_random_uuid(),
    UNIQUE (library_id, name)
);
CREATE TABLE groundedrun.skill_version (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    skill_id uuid NOT NULL REFERENCES groundedrun.skill,
    version integer NOT NULL CHECK (version > 0),
    author text NOT NULL REFERENCES groundedrun.account,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    definition jsonb NOT NULL CHECK (jsonb_typeof(definition)='object'),
    package bytea NOT NULL CHECK (octet_length(package) BETWEEN 1 AND 65536),
    digest text GENERATED ALWAYS AS (encode(sha256(package),'hex')) STORED,
    UNIQUE (skill_id, version),
    UNIQUE (skill_id, digest),
    UNIQUE (skill_id, id, author)
);
CREATE TABLE groundedrun.skill_review (
    version_id uuid PRIMARY KEY,
    skill_id uuid NOT NULL,
    author text NOT NULL,
    approved boolean NOT NULL,
    reviewer text NOT NULL REFERENCES groundedrun.account CHECK (reviewer <> author),
    note text NOT NULL CHECK (length(note) BETWEEN 1 AND 500),
    reviewed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (skill_id,version_id,author) REFERENCES groundedrun.skill_version(skill_id,id,author),
    UNIQUE (skill_id,version_id,approved)
);
-- Only an approved version of this exact skill can become active.
ALTER TABLE groundedrun.skill ADD FOREIGN KEY (id,active_version,approved)
    REFERENCES groundedrun.skill_review(skill_id,version_id,approved);

CREATE TABLE groundedrun.agent_skill_use (
    run_id uuid NOT NULL REFERENCES groundedrun.agent_run ON DELETE CASCADE,
    version_id uuid NOT NULL REFERENCES groundedrun.skill_version,
    reason text NOT NULL CHECK (reason IN ('NAME','KEYWORD')),
    position integer NOT NULL CHECK (position IN (1,2)),
    PRIMARY KEY (run_id,version_id),
    UNIQUE (run_id,position)
);

CREATE FUNCTION groundedrun.protect_skill_history() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Skill versions and reviews are append-only';
END $$;
CREATE TRIGGER protect_skill_version BEFORE UPDATE OR DELETE OR TRUNCATE ON groundedrun.skill_version
    FOR EACH STATEMENT EXECUTE FUNCTION groundedrun.protect_skill_history();
CREATE TRIGGER protect_skill_review BEFORE UPDATE OR DELETE OR TRUNCATE ON groundedrun.skill_review
    FOR EACH STATEMENT EXECUTE FUNCTION groundedrun.protect_skill_history();

-- Never include the package, matching terms, instructions or review comments in tenant audit.
CREATE FUNCTION groundedrun.audit_skill() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    skill uuid;
    prev text;
    following text;
BEGIN
    IF TG_TABLE_NAME='skill_version' THEN
        skill := NEW.skill_id;
        following := 'v'||NEW.version||' / PENDING';
    ELSIF TG_TABLE_NAME='skill_review' THEN
        skill := NEW.skill_id;
        SELECT 'v'||version||CASE WHEN NEW.approved THEN ' / APPROVED' ELSE ' / REJECTED' END
            INTO following FROM groundedrun.skill_version WHERE id=NEW.version_id;
    ELSE
        skill := NEW.id;
        SELECT 'v'||version||' / '||OLD.min_role INTO prev FROM groundedrun.skill_version WHERE id=OLD.active_version;
        SELECT 'v'||version||' / '||NEW.min_role INTO following FROM groundedrun.skill_version WHERE id=NEW.active_version;
        prev := coalesce(prev,'OFF');
        following := coalesce(following,'OFF');
    END IF;
    INSERT INTO groundedrun.management_audit
        (request_id,actor,tenant_id,workspace_id,library_id,action,target_type,target_id,previous_value,next_value,result)
    SELECT coalesce(nullif(current_setting('groundedrun.audit_request',true),'')::uuid,gen_random_uuid()),
           nullif(current_setting('groundedrun.audit_actor',true),''),w.tenant_id,w.id,l.id,
           coalesce(nullif(current_setting('groundedrun.audit_action',true),''),'DATABASE'),
           'skill',skill,prev,following,'SUCCESS'
    FROM groundedrun.skill s JOIN groundedrun.library l ON l.id=s.library_id
    JOIN groundedrun.workspace w ON w.id=l.workspace_id WHERE s.id=skill;
    RETURN NULL;
END $$;
CREATE TRIGGER audit_skill_version AFTER INSERT ON groundedrun.skill_version
    FOR EACH ROW EXECUTE FUNCTION groundedrun.audit_skill();
CREATE TRIGGER audit_skill_review AFTER INSERT ON groundedrun.skill_review
    FOR EACH ROW EXECUTE FUNCTION groundedrun.audit_skill();
CREATE TRIGGER audit_skill_activation AFTER UPDATE OF active_version,min_role ON groundedrun.skill
    FOR EACH ROW EXECUTE FUNCTION groundedrun.audit_skill();
