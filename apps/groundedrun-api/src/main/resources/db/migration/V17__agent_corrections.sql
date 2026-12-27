-- Model request counts remain provider-only. Track server completions on the actual tool calls.
ALTER TABLE groundedrun.agent_tool_call ADD COLUMN corrective boolean NOT NULL DEFAULT false;
