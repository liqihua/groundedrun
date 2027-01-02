-- Run with psql -XqAt -v ON_ERROR_STOP=1 before/after the upgrade, with writers stopped.
-- Fingerprint every legacy column of every business row, including JSON, vectors and object keys.
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SET LOCAL TIME ZONE 'UTC';
SELECT format($query$
    SELECT %L, count(*), encode(sha256(convert_to(coalesce(string_agg(h, '' ORDER BY h), ''), 'UTF8')), 'hex')
    FROM (SELECT encode(sha256(convert_to((to_jsonb(r) - %L::text[])::text, 'UTF8')), 'hex') h
          FROM groundedrun.%I r) s
$query$, tablename, CASE tablename WHEN 'library' THEN '{workspace_id}'
    WHEN 'agent_run' THEN '{app_id,app_version,app_debug,app_publication,routed_at,skill_started_at,skill_ms,evaluation}'
    WHEN 'agent_tool_call' THEN '{mcp_provider,mcp_tool}'
    WHEN 'library_member' THEN '{workspace_id,grant_id}' WHEN 'document_version' THEN '{work_scope}' WHEN 'version_index' THEN '{work_scope,cleanup_pending,cleanup_after}'
    WHEN 'experience_index' THEN '{work_scope,cleanup_pending}' WHEN 'source_run' THEN '{work_scope}' WHEN 'evaluation_job' THEN '{work_scope,model_revision}'
    ELSE '{}' END, tablename)
FROM pg_tables WHERE schemaname='groundedrun'
  AND tablename NOT IN ('flyway_schema_history','platform_admin','tenant','tenant_member',
                        'workspace','workspace_member','original_cleanup','management_audit','workspace_model','model_usage',
                        'agent_app','agent_app_version','agent_app_release',
                        'mcp_server','mcp_tool','mcp_grant',
                        'evaluation_proof','evaluation_review','evaluation_agent_case',
                        'skill','skill_version','skill_review','agent_skill_use','personal_memory')
ORDER BY tablename
\gexec
SELECT 'citations', sum(jsonb_array_length(citations)) FROM groundedrun.chat_run;
SELECT 'duplicate_names', count(*) FROM (SELECT name FROM groundedrun.library GROUP BY name HAVING count(*)>1) d;
COMMIT;
