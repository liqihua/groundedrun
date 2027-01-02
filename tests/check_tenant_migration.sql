-- Run on the disposable upgraded V21 copy before creating another tenant. All probe writes roll back.
BEGIN;
SET LOCAL search_path = groundedrun, public;
DO $$
DECLARE
    default_tenant uuid := '00000000-0000-0000-0000-000000000002';
    default_space uuid := '00000000-0000-0000-0000-000000000003';
    other_tenant uuid := gen_random_uuid();
    other_space uuid := gen_random_uuid();
    other_library uuid := gen_random_uuid();
    probe text := 'probe-' || gen_random_uuid();
BEGIN
    IF (SELECT count(*) FROM tenant)<>1 OR (SELECT count(*) FROM workspace)<>1
       OR NOT EXISTS (SELECT FROM workspace WHERE id=default_space AND tenant_id=default_tenant)
       OR EXISTS (SELECT FROM library WHERE workspace_id IS DISTINCT FROM default_space)
       OR EXISTS (SELECT FROM library l WHERE NOT EXISTS
                 (SELECT FROM library_member m WHERE m.library_id=l.id AND role='OWNER'))
       OR NOT EXISTS (SELECT FROM platform_admin WHERE username='admin')
       OR (SELECT count(*) FROM platform_admin)<>1 THEN
        RAISE EXCEPTION 'Unexpected legacy ownership';
    END IF;
    IF EXISTS (
        SELECT FROM account a
        LEFT JOIN tenant_member t ON t.username=a.username AND t.tenant_id=default_tenant
        LEFT JOIN workspace_member w ON w.username=a.username AND w.workspace_id=default_space
        WHERE CASE
            WHEN a.username='admin' THEN t.role IS DISTINCT FROM 'TENANT_ADMIN' OR w.role IS DISTINCT FROM 'WORKSPACE_ADMIN'
            WHEN EXISTS(SELECT FROM library_member m WHERE m.username=a.username) THEN
                t.role IS DISTINCT FROM 'TENANT_MEMBER' OR w.role IS DISTINCT FROM 'WORKSPACE_MEMBER'
            ELSE t.role IS NOT NULL OR w.role IS NOT NULL END
    ) OR (SELECT count(*) FROM active_library_member)<>(SELECT count(*) FROM library_member) THEN
        RAISE EXCEPTION 'Unexpected grants after backfill';
    END IF;

    INSERT INTO tenant(id,name) VALUES (other_tenant,'同名');
    INSERT INTO workspace VALUES (other_space,other_tenant,'同名');
    INSERT INTO account(username) VALUES (probe);
    INSERT INTO tenant_member VALUES (other_tenant,probe,'TENANT_ADMIN');
    INSERT INTO workspace_member VALUES (other_tenant,other_space,probe,'WORKSPACE_ADMIN');
    INSERT INTO library(id,name,workspace_id) VALUES (other_library,'同名',other_space);
    BEGIN
        INSERT INTO workspace_member VALUES (other_tenant,default_space,probe,'WORKSPACE_MEMBER');
        RAISE EXCEPTION 'Allowed a workspace from a different tenant';
    EXCEPTION WHEN foreign_key_violation THEN NULL;
    END;
    BEGIN
        INSERT INTO workspace_member VALUES (default_tenant,default_space,probe,'WORKSPACE_MEMBER');
        RAISE EXCEPTION 'Allowed a non-member of this tenant';
    EXCEPTION WHEN foreign_key_violation THEN NULL;
    END;
    BEGIN
        INSERT INTO library_member(library_id,username,role,workspace_id) VALUES (other_library,'admin','READER',default_space);
        RAISE EXCEPTION 'Allowed a library from a different workspace';
    EXCEPTION WHEN foreign_key_violation THEN NULL;
    END;
    BEGIN
        INSERT INTO library_member(library_id,username,role,workspace_id) VALUES (other_library,'admin','READER',other_space);
        RAISE EXCEPTION 'Allowed a non-member of this workspace';
    EXCEPTION WHEN foreign_key_violation THEN NULL;
    END;
END $$;
ROLLBACK;
