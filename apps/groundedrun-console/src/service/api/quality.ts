import type { ChatRun, Evidence } from './chat';
import { baseURL, request, scopeQuery } from './local';
import { locationLabel } from './knowledge';

export const stages: Record<string, string> = {
  context: '加载上下文',
  understanding: '问题理解',
  experience: '经验召回',
  memory: '记忆召回',
  rewrite: '查询改写',
  retrieval: '知识检索',
  review: '证据核验',
  agent: 'ReactAgent',
  searchKnowledge: '工具 · searchKnowledge',
  citation: '引用校验'
};
export const reasons = {
  incorrect: '回答错误',
  citation: '引用错误',
  missed: '检索遗漏',
  incomplete: '回答不完整',
  refusal: '错误拒答',
  misunderstood: '理解错了问题',
  other: '其他原因'
};
export const statuses = { running: '运行中', completed: '已回答', insufficient: '资料不足', failed: '失败' };
export const ratings = { helpful: '有帮助', unhelpful: '没有帮助' };
export const rewriteStatus = {
  applied: '已改写，保留原问题检索',
  unchanged: '无需改写',
  invalid: '改写未通过校验，已回退',
  unavailable: '改写不可用或超时，已回退'
};
export type Rating = keyof typeof ratings;
export interface Feedback {
  rating: Rating;
  reason: keyof typeof reasons | null;
  correction: string;
  note: string;
  source: Evidence['source'] | null;
  updatedAt: string;
}
interface Usage {
  inputTokens: number | null;
  outputTokens: number | null;
}
interface Latency extends Usage {
  durationMs: number | null;
  firstTokenMs: number | null;
}
export interface Metrics extends Latency {
  finishedAt: string | null;
  promptVersion: string | null;
  searchMode: 'hybrid' | 'rerank' | null;
  rewriteEnabled: boolean | null;
}
export interface Span extends Usage {
  sequence: number;
  stage: string;
  startMs: number;
  durationMs: number;
  status: 'ok' | 'skipped' | 'rejected' | 'fallback' | 'failed';
  summary: string;
  step: number | null;
  argument: string | null;
}
export interface RunSummary extends Latency {
  runId: string;
  question: string;
  model: string;
  status: ChatRun['status'];
  createdAt: string;
  rating: Rating | null;
  reason: Feedback['reason'];
}
const runs = `${baseURL}/chat/runs`;

export function listRuns(filters: Record<string, string>) {
  return request<{ items: RunSummary[]; total: number }>(`${runs}?${new URLSearchParams(filters)}`);
}

export function saveFeedback(id: string, edit: Omit<Feedback, 'source' | 'updatedAt'> & { chunkId: string | null }) {
  return request<Feedback>(`${runs}/${id}/feedback`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(edit)
  });
}
export function removeFeedback(id: string) {
  return request<undefined>(`${runs}/${id}/feedback`, { method: 'DELETE' });
}
export function sourceLink({
  documentId,
  versionId,
  chunkId
}: Pick<Evidence['source'], 'documentId' | 'versionId' | 'chunkId'>) {
  return { name: 'knowledge' as const, query: { ...scopeQuery(), documentId, versionId, chunkId } };
}
export function sourceLabel(source: Evidence['source']) {
  return [
    source.documentName,
    `v${source.versionNumber}`,
    locationLabel(source.location, source.heading) || `片段 ${source.ordinal}`
  ].join(' · ');
}
export function duration(value: number | null) {
  if (value === null) return '—';
  return value < 1000 ? `${value.toLocaleString()} ms` : `${(value / 1000).toFixed(2)} s`;
}
export function tokens(value: Usage) {
  return `${value.inputTokens ?? '—'} / ${value.outputTokens ?? '—'}`;
}
export function dateTime(value: string) {
  return new Date(value).toLocaleString('zh-CN', { hour12: false });
}
