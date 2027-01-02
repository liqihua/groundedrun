-- psql, on a disposable fixture. Exclude network/connection setup and warm the plan for 100 calls.
BEGIN;
CREATE TEMP TABLE timings (elapsed numeric);
DO $$
DECLARE
    lib uuid := (SELECT library_id FROM groundedrun.library_member WHERE role='READER' LIMIT 1);
    actor text := (SELECT username FROM groundedrun.library_member WHERE library_id=lib AND role='READER' LIMIT 1);
    legacy boolean := to_regclass('groundedrun.active_library_member') IS NULL;
    started timestamptz;
    grant_row record;
BEGIN
    FOR i IN 1..5100 LOOP
        started := clock_timestamp();
        IF legacy THEN
            SELECT role INTO STRICT grant_row FROM groundedrun.library_member WHERE library_id=lib AND username=actor;
        ELSE
            SELECT tenant_id,workspace_id,grant_id,access_epoch,workspace_epoch,role INTO STRICT grant_row
            FROM groundedrun.active_library_member WHERE library_id=lib AND username=actor;
        END IF;
        IF i > 100 THEN
            INSERT INTO timings VALUES (extract(epoch FROM clock_timestamp()-started)*1000000);
        END IF;
    END LOOP;
END $$;
SELECT count(*),round(avg(elapsed),2), percentile_disc(0.5) WITHIN GROUP (ORDER BY elapsed),
       percentile_disc(0.95) WITHIN GROUP (ORDER BY elapsed) FROM timings;
ROLLBACK;
