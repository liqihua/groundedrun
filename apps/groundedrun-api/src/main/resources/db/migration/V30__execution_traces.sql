-- Operational coordinates only. Historical rows keep nulls where timing/parentage was not measured.
ALTER TABLE groundedrun.model_usage
    ADD COLUMN parent_key text,
    ADD COLUMN embedding_ms double precision CHECK (embedding_ms >= 0);
ALTER TABLE groundedrun.agent_run
    ADD COLUMN routed_at timestamptz,
    ADD COLUMN skill_started_at timestamptz,
    ADD COLUMN skill_ms double precision CHECK (skill_ms >= 0);
ALTER TABLE groundedrun.agent_tool_call
    ADD COLUMN mcp_provider text,
    ADD COLUMN mcp_tool text;

CREATE INDEX usage_tenant_month ON groundedrun.model_usage(tenant_id,started_at);
CREATE INDEX agent_library_time ON groundedrun.agent_run(library_id,started_at DESC);
CREATE INDEX chat_thread_time ON groundedrun.chat_thread(library_id,username,id) WHERE NOT evaluation;

-- Keep the existing RAG visibility and personal ownership rules. Exclude evaluation threads.
-- Do not project questions, answers, prompts, tool parameters or source identifiers.
CREATE VIEW groundedrun.trace_run AS
SELECT r.id,r.library_id,r.username,'RAG'::text AS kind,r.status,r.created_at AS started_at,r.finished_at,
       r.duration_ms,r.first_token_ms,r.model,r.search_mode AS mode,NULL::text AS route_reason,
       NULL::text AS budget_reason,NULL::text AS clarification_reason,NULL::uuid AS parent_run_id,
       NULL::uuid AS app_id,NULL::int AS app_version,NULL::boolean AS app_debug,
       r.input_tokens IS NOT NULL OR r.output_tokens IS NOT NULL AS reported
FROM groundedrun.personal_run r
UNION ALL
SELECT a.id,a.library_id,a.username,'AGENT',a.status,a.started_at,a.finished_at,
       greatest(0,extract(epoch FROM (a.finished_at-a.started_at))*1000)::double precision,NULL,
       a.model,coalesce(a.execution_mode,a.mode),a.route_reason,a.budget_reason,a.clarification_reason,
       a.parent_run_id,a.app_id,a.app_version,a.app_debug,coalesce(a.model_calls,0)>0
FROM groundedrun.agent_run a;
