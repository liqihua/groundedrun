-- Run only on the disposable database populated by test_skills.py.
-- Roll back even the unexpected success of a guard check.
BEGIN;
DO $$
DECLARE
    rejected groundedrun.skill_review%ROWTYPE;
    candidate groundedrun.skill_version%ROWTYPE;
BEGIN
    SELECT * INTO STRICT rejected FROM groundedrun.skill_review WHERE NOT approved LIMIT 1;
    INSERT INTO groundedrun.skill_version(skill_id,version,author,definition,package)
        SELECT v.skill_id,(SELECT max(version)+1 FROM groundedrun.skill_version WHERE skill_id=v.skill_id),
               v.author,v.definition,v.package||convert_to('test-only','UTF8')
        FROM groundedrun.skill_version v WHERE v.id=rejected.version_id
        RETURNING * INTO STRICT candidate;
    BEGIN
        UPDATE groundedrun.skill_version SET package='replacement' WHERE id=candidate.id;
        RAISE EXCEPTION 'package update succeeded';
    EXCEPTION WHEN raise_exception THEN
        IF SQLERRM <> 'Skill versions and reviews are append-only' THEN RAISE; END IF;
    END;
    BEGIN
        DELETE FROM groundedrun.skill_review WHERE version_id=rejected.version_id;
        RAISE EXCEPTION 'review deletion succeeded';
    EXCEPTION WHEN raise_exception THEN
        IF SQLERRM <> 'Skill versions and reviews are append-only' THEN RAISE; END IF;
    END;
    BEGIN
        INSERT INTO groundedrun.skill_review(version_id,skill_id,author,approved,reviewer,note)
            VALUES (candidate.id,candidate.skill_id,candidate.author,true,candidate.author,'test');
        RAISE EXCEPTION 'self approval succeeded';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
    BEGIN
        UPDATE groundedrun.skill SET active_version=rejected.version_id WHERE id=rejected.skill_id;
        RAISE EXCEPTION 'rejected skill activated';
    EXCEPTION WHEN foreign_key_violation THEN NULL;
    END;
    BEGIN
        UPDATE groundedrun.skill SET active_version=candidate.id WHERE id=candidate.skill_id;
        RAISE EXCEPTION 'pending skill activated';
    EXCEPTION WHEN foreign_key_violation THEN NULL;
    END;
END $$;
ROLLBACK;
