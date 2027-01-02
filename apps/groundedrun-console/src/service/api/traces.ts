import { baseURL, request } from './local';

export interface Thresholds {
  slowMs: number;
  highCost: number;
  failurePercent: number;
}
export interface Usage {
  calls: number;
  blocked: number;
  pending: number;
  missing: number;
  errors: number;
  inputTokens: number;
  outputTokens: number;
  knownCost: string;
  embeddings: number;
  embeddingTokens: number;
  embeddingMissing: number;
}
export interface TraceRun {
  runId: string;
  kind: 'RAG' | 'AGENT';
  status: string;
  startedAt: string;
  finishedAt: string | null;
  durationMs: number;
  firstTokenMs: number | null;
  model: string | null;
  mode: string | null;
  routeReason: string | null;
  budgetReason: string | null;
  clarificationReason: string | null;
  parentRunId: string | null;
  appId: string | null;
  appVersion: number | null;
  appDebug: boolean | null;
  usage: Usage;
  alerts: string[];
}
interface Timed {
  status: string;
  durationMs: number | null;
  offsetMs: number | null;
}
export interface Stage extends Timed {
  key: string;
  category: string;
  name: string | null;
  count: number | null;
  corrective: boolean;
  retrieval: {
    backend: string;
    embeddingMs: number | null;
    vectorMs: number | null;
    bm25Ms: number | null;
    fusionMs: number | null;
    rerankMs: number | null;
  } | null;
}
export interface Call extends Timed {
  id: string;
  parentKey: string | null;
  kind: 'CHAT' | 'EMBEDDING';
  purpose: string;
  provider: string;
  model: string;
  reason: string | null;
  inputTokens: number | null;
  outputTokens: number | null;
  inputPrice: number;
  outputPrice: number;
  cost: string | null;
}
export interface TraceDetail {
  run: TraceRun;
  stages: Stage[];
  calls: Call[];
}
export interface TracePage {
  items: TraceRun[];
  more: boolean;
  thresholds: Thresholds;
}
export interface ScopeStats {
  workspaceId: string | null;
  name: string | null;
  archived: boolean;
  runs: number;
  finished: number;
  failures: number;
  partial: number;
  slow: number;
  p95Ms: number | null;
  usage: Usage;
  costLimit: number | null;
  alerts: string[];
}
export interface TenantReport {
  month: string;
  thresholds: Thresholds;
  totals: ScopeStats;
  workspaces: ScopeStats[];
  workloads: { purpose: string; usage: Usage }[];
}
export const listTraces = (filter: URLSearchParams, signal: AbortSignal) =>
  request<TracePage>(`${baseURL}/chat/traces?${filter}`, { signal });
export const getTrace = (id: string, signal: AbortSignal) =>
  request<TraceDetail>(`${baseURL}/chat/traces/${encodeURIComponent(id)}`, { signal });
export const tenantReport = (id: string, month: string, signal: AbortSignal) =>
  request<TenantReport>(`${baseURL}/tenants/${id}/traces?month=${encodeURIComponent(month)}`, { signal });
