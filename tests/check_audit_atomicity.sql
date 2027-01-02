-- Isolated release database only. DDL and all probes are rolled back together.
BEGIN;
SET LOCAL lock_timeout = '3s';
SET LOCAL search_path = groundedrun,public;
ALTER TABLE management_audit ADD CONSTRAINT inject_audit_fault
    CHECK (action <> 'FAULT_INJECTION') NOT VALID;
SET LOCAL groundedrun.audit_action='FAULT_INJECTION';
SET LOCAL groundedrun.audit_actor='admin';
DO $$
DECLARE
    lib uuid := (SELECT library_id FROM library_member WHERE role='READER' LIMIT 1);
    actor text := (SELECT username FROM library_member WHERE role='READER' AND library_id=lib LIMIT 1);
    old_grant uuid := (SELECT grant_id FROM library_member WHERE library_id=lib AND username=actor);
    constraint_id text;
    statement text;
BEGIN
    IF old_grant IS NULL THEN RAISE EXCEPTION 'Need a READER fixture'; END IF;
    BEGIN
        UPDATE library_member SET role='EDITOR' WHERE library_id=lib AND username=actor;
        RAISE EXCEPTION 'Missing success audit';
    EXCEPTION WHEN check_violation THEN
        GET STACKED DIAGNOSTICS constraint_id = CONSTRAINT_NAME;
        IF constraint_id <> 'inject_audit_fault' THEN RAISE; END IF;
    END;
    IF NOT EXISTS (SELECT FROM library_member WHERE library_id=lib AND username=actor
                   AND role='READER' AND grant_id=old_grant) THEN
        RAISE EXCEPTION 'Changed permission despite failed audit';
    END IF;
    FOREACH statement IN ARRAY ARRAY['UPDATE management_audit SET result=result WHERE false',
            'DELETE FROM management_audit WHERE false','TRUNCATE management_audit'] LOOP
        BEGIN
            EXECUTE statement;
            RAISE EXCEPTION 'Allowed audit mutation';
        EXCEPTION WHEN raise_exception THEN
            IF SQLERRM <> 'Management audit is append-only' THEN RAISE; END IF;
        END;
    END LOOP;
END $$;
ROLLBACK;
