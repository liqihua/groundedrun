import { apiFetch, baseURL, request } from './local';
import { readEvents } from './stream';
import type { Role } from './libraries';

export const toolLabels: Record<string, string> = {
  listDocuments: '查找文档',
  getDocumentStatus: '检查文档状态',
  getDocumentVersions: '查看版本历史',
  searchKnowledge: '检索知识库',
  getSourceSyncStatus: '检查知识源同步',
  unknown: '未知工具'
};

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

export type Observation = Hit | DocumentInfo | DocumentStatus | Revision | SyncInfo;
export interface TraceStep extends AuditStep {
  summary?: string;
  items?: Observation[];
}
export interface RunInfo {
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
export interface RunMetrics {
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
}
export interface RunAudit {
  run: RunInfo & RunMetrics;
  steps: AuditStep[];
}

export type PlanState = 'PENDING' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'SKIPPED' | 'WAITING_USER';

type StatusCondition = 'PARSE_READY' | 'PARSE_FAILED' | 'INDEX_READY' | 'INDEX_FAILED';

export interface TaskPlan {
  executionMode: 'direct' | 'planned' | 'react';
  toolCount: number;
  mode: 'agent' | 'rules' | 'planned' | 'semantic';
  steps: {
    stepId: number;
    tool: string;
    dependsOn: string[];
    requires: number[];
    targetIndex?: number;
    condition?: StatusCondition | 'ALL' | 'ANY';
    criteria?: { target: number; condition: StatusCondition }[];
    state?: PlanState;
  }[];
}

type AgentEvent =
  | { type: 'started'; data: { runId: string; maxCalls: number } }
  | { type: 'planning_model'; data: object }
  | { type: 'budget_exhausted'; data: { reason: BudgetReason } }
  | { type: 'planning'; data: TaskPlan }
  | { type: 'plan_step'; data: { stepId: number; state: PlanState } }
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

export async function diagnose(
  requestBody: { task: string; documentId?: string },
  signal: AbortSignal,
  receive: (event: AgentEvent) => void
) {
  const response = await apiFetch(`${runs}/stream`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream, application/problem+json' },
    body: JSON.stringify(requestBody),
    signal
  });
  if (!response.ok) {
    const problem = await response.json().catch(() => ({}));
    throw new Error(problem.detail || `排查请求失败（${response.status}）`);
  }
  await readEvents(response, receive, '连接中断，可在最近任务中查看执行状态。');
}
