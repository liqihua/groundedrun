import type { Evidence } from './chat';
import { baseURL, request } from './local';

export const strategies = {
  hybrid: '混合检索',
  rerank: '混合 + 重排',
  rewrite: '混合 + 改写',
  rewrite_rerank: '混合 + 重排 + 改写'
};
export const jobStates = {
  queued: '排队中',
  running: '运行中',
  completed: '已完成',
  failed: '失败',
  cancelled: '已取消'
};
export type Strategy = keyof typeof strategies;
export interface Dataset {
  id: string;
  name: string;
  count: number;
}
export interface Example {
  question: string;
  context: string[];
  expectedAnswer: string;
  expectedChunkIds: string[];
  abstain: boolean;
}
export interface Item {
  id: string;
  example: Example;
  stale: boolean;
  originRunId: string | null;
}
export interface Job {
  id: string;
  datasetId: string;
  name: string;
  status: keyof typeof jobStates;
  total: number;
  done: number;
  strategies: (Strategy | 'auto' | 'economy')[];
  backend: string;
  model: string;
  message: string | null;
  createdAt: string;
  finishedAt: string | null;
  experienceThreshold: number | null;
  experienceCount: number;
}
export const issues = {
  experience: '经验召回',
  rewrite: '查询改写',
  retrieval: '文档检索',
  review: '证据核验',
  generation: '答案生成',
  citation: '引用校验',
  execution: '执行异常',
  manual: '待人工复核'
};
export type Issue = keyof typeof issues;
interface Score {
  diagnosis?: { stage: Issue; reason: string } | null;
  status: string;
  fallback: boolean;
  passed: boolean;
  answerMatch: boolean | null;
  refused: boolean | null;
  recall: number | null;
  reciprocalRank: number | null;
  correctCitations: number;
  citations: number;
  durationMs: number | null;
}
export interface Result {
  position: number;
  caseId: string;
  strategy: Strategy;
  example: Example;
  runId: string;
  answer: string;
  score: Score;
  assisted: boolean;
  experienceHits: number;
  inputTokens: number | null;
  outputTokens: number | null;
}
interface Summary {
  strategy: Strategy;
  measured: number;
  failed: number;
  fallback: number;
  passRate: number | null;
  recall: number | null;
  mrr: number | null;
  citationPrecision: number | null;
  refusalAccuracy: number | null;
  averageMs: number | null;
  p95Ms: number | null;
}
interface ComparisonSide {
  metrics: Summary;
  hitRate: number | null;
  citationMatchRate: number | null;
  answerMatchRate: number | null;
  averageTokens: number | null;
}
interface AcceptanceCheck {
  code: string;
  label: string;
  actual: number | null;
  unit: 'rate' | 'count';
  operator: '>=' | '<=';
  threshold: number;
  met: boolean;
}
export interface Comparison {
  acceptance: {
    version: string;
    status: 'pending' | 'inconclusive' | 'failed' | 'passed';
    checks: AcceptanceCheck[];
  };
  strategy: Strategy;
  measured: number;
  failed: number;
  fallback: number;
  improved: number;
  regressed: number;
  hits: number;
  tokenPairs: number;
  baseline: ComparisonSide;
  assisted: ComparisonSide;
}
export interface Report {
  job: Job;
  summaries: Summary[];
  comparisons: Comparison[];
  results: Result[];
}
export interface Dashboard {
  from: string;
  to: string;
  totals: {
    total: number;
    answered: number;
    insufficient: number;
    failed: number;
    rated: number;
    helpful: number;
    searched: number;
    hit: number;
    fallback: number;
    inputTokens: number | null;
    outputTokens: number | null;
    averageMs: number | null;
    p95Ms: number | null;
  };
  trend: {
    day: string;
    total: number;
    answered: number;
    insufficient: number;
    failed: number;
    helpful: number;
    unhelpful: number;
    tokens: number | null;
  }[];
  failures: { name: string; count: number }[];
  reasons: { name: string; count: number }[];
  slow: { runId: string; question: string; model: string; durationMs: number }[];
}
const root = `${baseURL}/chat/evaluation`;
const sets = `${root}/datasets`;
const jobs = `${root}/jobs`;
function body(value: unknown, method = 'POST') {
  return { method, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(value) };
}
export const targets = (ids: string[]) => request<Evidence['source'][]>(`${sets}/targets?ids=${ids.join(',')}`);
export const listDatasets = () => request<Dataset[]>(sets);
export const createDataset = (name: string) => request<Dataset>(sets, body({ name }));
export const renameDataset = (id: string, name: string) => request<undefined>(`${sets}/${id}`, body({ name }, 'PUT'));
export const archiveDataset = (id: string) => request<undefined>(`${sets}/${id}`, { method: 'DELETE' });
export const listCases = (id: string) => request<Item[]>(`${sets}/${id}/cases`);
export const deleteCase = (id: string, key: string) =>
  request<undefined>(`${sets}/${id}/cases/${key}`, { method: 'DELETE' });
export function saveCase(id: string, item: Example, { key, origin }: { key: string; origin: string }) {
  const suffix = origin ? `?originRunId=${origin}` : '';
  return request<undefined>(`${sets}/${id}/cases${key ? `/${key}` : suffix}`, body(item, key ? 'PUT' : 'POST'));
}
export function importCases(id: string, file: File) {
  const data = new FormData();
  data.append('file', file);
  return request<{ imported: number }>(`${sets}/${id}/import`, { method: 'POST', body: data });
}
export const startJob = (datasetId: string, modes: Strategy[], compareExperience = false) =>
  request<{ id: string }>(jobs, body({ datasetId, strategies: modes, compareExperience }));
export const listJobs = () => request<Job[]>(jobs);
export const report = (id: string) => request<Report>(`${jobs}/${id}`);
export const cancelJob = (id: string) => request<undefined>(`${jobs}/${id}/cancel`, { method: 'POST' });
export const dashboard = (days: number) => request<Dashboard>(`${baseURL}/chat/quality/dashboard?days=${days}`);
export function percent(value: number | null) {
  return value === null ? '—' : `${(value * 100).toFixed(1)}%`;
}
export function problem(error: unknown) {
  return error instanceof Error ? error.message : '请求失败，请重试';
}
