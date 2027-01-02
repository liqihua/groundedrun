-- One existing installation represents one organization. Never infer owners from names.
-- Flyway runs the complete migration, including these checks, in a PostgreSQL transaction.
LOCK TABLE groundedrun.library, groundedrun.library_member IN ACCESS EXCLUSIVE MODE;

CREATE TABLE groundedrun.platform_admin (
    username text PRIMARY KEY REFERENCES groundedrun.account
);
INSERT INTO groundedrun.platform_admin VALUES ('admin');

CREATE TABLE groundedrun.tenant (
    id uuid PRIMARY KEY,
    name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 120),
    active boolean NOT NULL DEFAULT true,
    access_epoch uuid NOT NULL DEFAULT gen_random_uuid()
);
CREATE TABLE groundedrun.tenant_member (
    tenant_id uuid NOT NULL REFERENCES groundedrun.tenant,
    username text NOT NULL REFERENCES groundedrun.account,
    role text NOT NULL CHECK (role IN ('TENANT_ADMIN','TENANT_MEMBER')),
    PRIMARY KEY (tenant_id,username)
);
CREATE INDEX tenants_by_user ON groundedrun.tenant_member(username,tenant_id);

CREATE TABLE groundedrun.workspace (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL REFERENCES groundedrun.tenant,
    name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 120),
    UNIQUE (tenant_id,id)
);
CREATE TABLE groundedrun.workspace_member (
    tenant_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    username text NOT NULL,
    role text NOT NULL CHECK (role IN ('WORKSPACE_ADMIN','WORKSPACE_MEMBER')),
    PRIMARY KEY (workspace_id,username),
    FOREIGN KEY (tenant_id,workspace_id) REFERENCES groundedrun.workspace(tenant_id,id),
    FOREIGN KEY (tenant_id,username) REFERENCES groundedrun.tenant_member(tenant_id,username) ON DELETE CASCADE
);
CREATE INDEX workspaces_by_user ON groundedrun.workspace_member(username,tenant_id,workspace_id);

INSERT INTO groundedrun.tenant(id,name) VALUES ('00000000-0000-0000-0000-000000000002','默认租户');
INSERT INTO groundedrun.workspace(id,tenant_id,name)
    SELECT '00000000-0000-0000-0000-000000000003',id,'默认工作空间' FROM groundedrun.tenant;
INSERT INTO groundedrun.tenant_member
    SELECT t.id,u.username,CASE WHEN u.username='admin' THEN 'TENANT_ADMIN' ELSE 'TENANT_MEMBER' END
    FROM groundedrun.tenant t CROSS JOIN
        (SELECT username FROM groundedrun.library_member UNION SELECT username FROM groundedrun.platform_admin) u;
INSERT INTO groundedrun.workspace_member
    SELECT w.tenant_id,w.id,m.username,
           CASE WHEN m.role='TENANT_ADMIN' THEN 'WORKSPACE_ADMIN' ELSE 'WORKSPACE_MEMBER' END
    FROM groundedrun.workspace w JOIN groundedrun.tenant_member m ON m.tenant_id=w.tenant_id;

ALTER TABLE groundedrun.library ADD COLUMN workspace_id uuid;
UPDATE groundedrun.library SET workspace_id=(SELECT id FROM groundedrun.workspace);
-- A composite FK on each side prevents granting a library using another workspace's membership.
ALTER TABLE groundedrun.library_member ADD COLUMN workspace_id uuid,
    ADD COLUMN grant_id uuid NOT NULL DEFAULT gen_random_uuid();
UPDATE groundedrun.library_member m SET workspace_id=l.workspace_id FROM groundedrun.library l WHERE l.id=m.library_id;

DO $$
BEGIN
    IF EXISTS (SELECT FROM groundedrun.library l WHERE NOT EXISTS
              (SELECT FROM groundedrun.library_member m WHERE m.library_id=l.id AND m.role='OWNER')) THEN
        RAISE EXCEPTION 'V22: library without OWNER, verify original memberships before retrying';
    END IF;
    IF EXISTS (
        SELECT FROM groundedrun.chat_run r JOIN groundedrun.chat_thread t ON t.id=r.thread_id
        CROSS JOIN LATERAL jsonb_array_elements(r.citations) c
        LEFT JOIN groundedrun.document d ON d.id=(c->'source'->>'documentId')::uuid AND d.library_id=t.library_id
        LEFT JOIN groundedrun.document_version v ON v.id=(c->'source'->>'versionId')::uuid AND v.document_id=d.id
        LEFT JOIN groundedrun.chunk x ON x.id=(c->'source'->>'chunkId')::uuid AND x.version_id=v.id
        WHERE x.id IS NULL
    ) THEN
        RAISE EXCEPTION 'V22: orphaned or cross-library citation, verify original references before retrying';
    END IF;
END $$;

ALTER TABLE groundedrun.library ALTER COLUMN workspace_id SET NOT NULL,
    ADD FOREIGN KEY (workspace_id) REFERENCES groundedrun.workspace,
    ADD UNIQUE (workspace_id,id);
ALTER TABLE groundedrun.library_member ALTER COLUMN workspace_id SET NOT NULL,
    ADD FOREIGN KEY (workspace_id,library_id) REFERENCES groundedrun.library(workspace_id,id),
    ADD FOREIGN KEY (workspace_id,username) REFERENCES groundedrun.workspace_member(workspace_id,username)
        ON DELETE CASCADE;
CREATE INDEX libraries_by_user ON groundedrun.library_member(username,workspace_id,library_id);

-- A membership disappears transactionally with its parent. Suspending a tenant hides, but keeps, grants.
CREATE VIEW groundedrun.active_library_member AS
    SELECT w.tenant_id,m.workspace_id,m.library_id,m.username,m.role,m.grant_id,t.access_epoch
    FROM groundedrun.library_member m
    JOIN groundedrun.workspace w ON w.id=m.workspace_id
    JOIN groundedrun.tenant t ON t.id=w.tenant_id AND t.active;
