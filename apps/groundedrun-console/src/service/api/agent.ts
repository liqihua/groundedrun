import { apiFetch, baseURL, request } from './local';
import { readEvents } from './stream';
import type { AgentTarget } from './agent-apps';
import type { Role } from './libraries';

export const toolLabels: Record<string, string> = {
  listDocuments: '查找文档',
  getDocumentStatus: '检查文档状态',
  getDocumentVersions: '查看版本历史',
  searchKnowledge: '检索知识库',
  getSourceSyncStatus: '检查知识源同步',
  unknown: '未知工具'
};

export function toolLabel(name: string) {
  if (!name.startsWith('mcp_')) return toolLabels[name] || name;
  return `MCP · ${name.slice(4, -33)} · ${name.slice(-6)}`;
}

export const runLabels: Record<string, string> = {
  running: '执行中',
  completed: '已完成',
  clarification: '待确认',
  partial: '部分完成',
  failed: '执行失败',
  no_tool: '未调用工具',
  no_tools: '无可用工具',
  blocked: '访问受限',
  cancelled: '已停止'
};

export const stepLabels: Record<string, string> = {
  running: '执行中',
  ok: '成功',
  limit: '已达上限',
  disabled: '已停用',
  denied: '无权限',
  missing: '未找到',
  unavailable: '未执行',
  changed: '工具定义已变化',
  remote_error: '远端调用失败',
  protocol_error: '协议错误',
  auth_failed: '认证失败',
  unsupported_result: '不支持的返回值',
  invalid: '参数无效',
  ambiguous: '存在重名',
  timeout: '超时',
  interrupted: '已中断',
  failed: '失败',
  unknown: '未知工具'
};

export interface AgentTool {
  name: string;
  description: string;
  enabled: boolean;
  minimumRole: Role;
  maxCallsPerRun: number;
  timeoutMs: number;
}

export interface AuditStep {
  sequence: number;
  tool: string;
  status: string;
  durationMs: number;
  resultCount: number;
  corrective?: boolean;
}

interface Hit {
  documentId: string;
  name: string;
  version: number;
  versionId: string;
  chunkId: string;
  excerpt: string;
}
interface DocumentInfo {
  documentId: string;
  name: string;
  sourceName: string | null;
  withdrawn: boolean;
}
interface DocumentStatus {
  file: DocumentInfo;
  latestVersion: number;
  searchableVersion: number | null;
  parseState: string;
  indexState: string;
  indexedCount: number;
  totalChunks: number;
}
interface Revision {
  versionId: string;
  number: number;
  createdAt: string;
  parseState: string;
}
interface SyncInfo {
  name: string;
  enabled: boolean;
  status: string;
  lastRunAt: string | null;
  documents: number;
  added: number;
  updated: number;
  hidden: number;
  skipped: number;
  failures: number;
}

export type Observation = { mcpText: string } | Hit | DocumentInfo | DocumentStatus | Revision | SyncInfo;
export interface TraceStep extends AuditStep {
  summary?: string;
  items?: Observation[];
}
export interface RunInfo {
  appId: string | null;
  appVersion: number | null;
  appDebug: boolean | null;
  runId: string;
  status: string;
  startedAt: string;
  finishedAt: string | null;
}
export const budgetLabels = {
  model_calls: '已达到模型调用次数上限',
  input_tokens: '已达到输入 Token 上限',
  total_tokens: '已达到总 Token 上限',
  timeout: '任务已超时',
  missing_usage: '模型用量不完整，无法继续核算预算'
};
type BudgetReason = keyof typeof budgetLabels;
export const routeLabels: Record<string, string> = {
  CUSTOM_AGENT: '按指定版本的提示词和工具清单执行。',
  BOUND_STEPS: '目标和步骤已明确，直接执行工具。',
  DOCUMENT_GUIDANCE: '按原问题检索使用说明，核对相关原文和版本。',
  SYMPTOM_LOOKUP: '根据故障描述检索相关资料，仍需现场信息确认原因。',
  CHECK_STATUS: '先核实文档状态，只有满足条件才查历史。',
  CONFIRM_SCOPE: '逐份查询的范围需要确认，交给模型判断一次。',
  EXTRACT_FIELDS: '需要从多项要求中提取参数，模型规划一次，服务端核验后执行。',
  DYNAMIC_TASK: '需要结合中间结果判断下一步，由 ReactAgent 动态排查。',
  INCOMPLETE_ARGUMENTS: '无法预先确定全部工具和参数，由 ReactAgent 选择。',
  EXECUTOR_DISABLED: '当前服务已关闭直接执行，使用 ReactAgent。',
  UNSAFE_PLAN: '无法确定安全的执行范围，等待补充信息。',
  MODEL_REQUIRED: '该任务需要聊天模型，但本次允许的调用次数为零。',
  SCOPE_REQUIRED: '两份文档的历史查询范围尚未确定。',
  NO_MODEL_BUDGET: '当前预算不调用聊天模型，请直接确认查询范围。',
  USER_CHOICE: '已按你的选择继续排查，重新核实工具权限和文档状态。',
  TOOLS_UNAVAILABLE: '缺少可用工具，已在执行前停止。'
};

export const skipLabels: Record<string, string> = {
  CONDITION_FALSE: '条件未满足',
  UNKNOWN_STATE: '状态尚未确定',
  WAITING_USER: '等待确认目标',
  PRIOR_FAILURE: '前序步骤失败',
  BUDGET: '运行预算已用完'
};

export interface Clarification {
  expiresAt: string;
  options: { key: string; label: string; documentId: string | null }[];
}

export interface RunMetrics {
  routeReason: string | null;
  clarificationReason: string | null;
  parentRunId: string | null;
  resumeChoice: string | null;
  resumedBy: string | null;
  startedCalls: number | null;
  maxModelCalls: number | null;
  maxInputTokens: number | null;
  maxTotalTokens: number | null;
  timeoutMs: number | null;
  executionMode: 'direct' | 'planned' | 'react' | 'clarify' | null;
  model: string | null;
  modelCalls: number | null;
  planningCalls: number;
  planningInputTokens: number | null;
  planningOutputTokens: number | null;
  planningMs: number | null;
  budgetReason: BudgetReason | null;
  requestedCalls: number | null;
  meteredCalls: number | null;
  inputTokens: number | null;
  outputTokens: number | null;
  durationMs: number | null;
}
export interface RecentRun extends RunInfo {
  stepCount: number;
  firstTool: string | null;
  resumed: boolean;
}
export interface RunAudit {
  skills: { id: string; name: string; version: number; reason: 'NAME' | 'KEYWORD' }[];
  run: RunInfo & RunMetrics;
  steps: AuditStep[];
  skipped: {
    stepId: number;
    tool: string;
    targetIndex: number | null;
    reason: string;
    conditionLabel: string | null;
  }[];
}

export type PlanState = 'PENDING' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'SKIPPED' | 'WAITING_USER';

type StatusCondition = 'PARSE_READY' | 'PARSE_FAILED' | 'INDEX_READY' | 'INDEX_FAILED';

interface RouteInfo {
  routeReason: string;
  maxModelCalls: number;
}

export interface TaskPlan extends RouteInfo {
  executionMode: 'direct' | 'planned' | 'react';
  toolCount: number;
  mode: 'agent' | 'rules' | 'planned' | 'semantic' | 'guide' | 'symptom';
  steps: {
    stepId: number;
    tool: string;
    dependsOn: string[];
    requires: number[];
    targetIndex?: number;
    condition?: StatusCondition | 'ALL' | 'ANY';
    criteria?: { target: number; condition: StatusCondition }[];
    state?: PlanState;
    reason?: string;
  }[];
}

type AgentEvent =
  | { type: 'memory'; data: { count: number } }
  | { type: 'started'; data: { runId: string; maxCalls: number } }
  | { type: 'planning_model'; data: RouteInfo }
  | { type: 'budget_exhausted'; data: { reason: BudgetReason } }
  | { type: 'planning'; data: TaskPlan }
  | { type: 'plan_step'; data: { stepId: number; state: PlanState; reason?: string } }
  | { type: 'tool_selected'; data: { tool: string } }
  | { type: 'tool_started'; data: { sequence: number; tool: string } }
  | { type: 'tool_finished'; data: AuditStep }
  | { type: 'verifying'; data: object }
  | { type: 'repairing'; data: { tool: string } }
  | { type: 'summarizing'; data: object }
  | {
      type: 'done';
      data: {
        runId: string;
        status: string;
        answer: string;
        clarification: Clarification | null;
        steps: (Omit<AuditStep, 'resultCount'> & { summary: string; items: Observation[] })[];
      };
    }
  | { type: 'failed'; data: { status: string; message: string } };

const agent = `${baseURL}/chat/agent`;
const runs = `${agent}/runs`;

export const recentRuns = () => request<RecentRun[]>(runs);
export const inspectRun = (id: string) => request<RunAudit>(`${runs}/${id}`);
export const cancelRun = (id: string) => request<RunInfo>(`${runs}/${id}/cancel`, { method: 'POST' });
export const listTools = () => request<AgentTool[]>(`${agent}/tools`);
export const setTool = (name: string, enabled: boolean) =>
  request<undefined>(`${agent}/tools/${encodeURIComponent(name)}`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ enabled })
  });

export class ConfirmationExpired extends Error {}

export async function diagnose(
  requestBody:
    | { task: string; maxModelCalls?: number; app?: AgentTarget; memory?: boolean }
    | { parentRunId: string; choice: string },
  signal: AbortSignal,
  receive: (event: AgentEvent) => void
) {
  const resume = 'parentRunId' in requestBody;
  const path = resume ? `/${encodeURIComponent(requestBody.parentRunId)}/resume` : '';
  const response = await apiFetch(`${runs}${path}/stream`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream, application/problem+json' },
    body: JSON.stringify(resume ? { choice: requestBody.choice } : requestBody),
    signal
  });
  if (!response.ok) {
    if (resume && response.status === 404) {
      throw new ConfirmationExpired('此确认已失效或已使用。请查看最近任务，或重新排查。');
    }
    const problem = await response.json().catch(() => ({}));
    throw new Error(problem.detail || `排查请求失败（${response.status}）`);
  }
  await readEvents(response, receive, '连接中断，可在最近任务中查看执行状态。');
}
