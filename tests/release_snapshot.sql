-- For small isolated copies, with all writers stopped. Include audit rows, scope epochs and cleanup queues.
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL TIME ZONE 'UTC';
SELECT format($query$
    SELECT %L,count(*),encode(sha256(convert_to(coalesce(string_agg(h,'' ORDER BY h),''),'UTF8')),'hex')
    FROM (SELECT encode(sha256(convert_to(to_jsonb(r)::text,'UTF8')),'hex') h FROM groundedrun.%I r) s
$query$,tablename,tablename)
FROM pg_tables WHERE schemaname='groundedrun' ORDER BY tablename
\gexec
COMMIT;
