import { baseURL, request } from './local';
import type { Strategy } from './evaluation';
import type { Feedback } from './quality';

export const categories = {
  rewrite: '查询改写',
  retrieval: '知识检索',
  verification: '证据核验',
  refusal: '资料不足与拒答'
};
export const states = { pending: '待审核', enabled: '已启用', disabled: '已停用' };
export const indexStates = {
  inactive: '未启用',
  pending: '等待建索引',
  ready: '可召回',
  failed: '索引失败',
  blocked: '来源不可用',
  expired: '已过期'
};
export const recallStates = {
  hit: '已召回相似经验',
  skipped: '检索条件已明确，跳过经验召回和自动改写',
  filtered: '候选经验不适用，沿用当前检索策略',
  empty: '没有匹配的经验',
  incomplete: '暂无匹配，部分经验索引未就绪',
  fallback: '经验召回暂不可用'
};
export const kinds = {
  helpful: '用户好评',
  correction: '用户纠错',
  supplement: '补充检索成功',
  evaluation: '评测策略对比'
};
export const actions = {
  create: '创建',
  edit: '编辑',
  approve: '审核通过',
  disable: '停用',
  submit: '重新送审',
  restore: '恢复历史版本'
};
export type Decision = Exclude<keyof typeof actions, 'create' | 'edit'>;
export interface Content {
  name: string;
  category: keyof typeof categories;
  scenario: string;
  guidance: string;
}
interface Reference {
  kind: keyof typeof kinds;
  runId: string;
  comparedId: string | null;
  occurredAt: string;
}
export interface Source {
  ref: Reference;
  question: string;
  queries: string[];
  reason: Feedback['reason'];
  correction: string | null;
  chunkId: string | null;
  heading: string | null;
  strategy: Strategy | null;
  comparedStrategy: Strategy | null;
}
export interface Revision {
  version: number;
  content: Content;
  state: keyof typeof states;
  action: keyof typeof actions;
  actor: string;
  note: string;
  createdAt: string;
  expiresAt: string | null;
}
export interface Entry {
  id: string;
  source: Source | null;
  model: string | null;
  current: Revision;
  backend: string;
  indexState: keyof typeof indexStates;
  useCount: number;
  lastUsedAt: string | null;
}
export interface ExperienceHit extends Pick<Content, 'name' | 'category' | 'guidance'> {
  id: string;
  version: number;
  score: number;
  backend: string;
}
export interface RecallResult {
  backend: string;
  status: keyof typeof recallStates;
  hits: ExperienceHit[];
}
export interface Page<T> {
  items: T[];
  total: number;
}

const root = `${baseURL}/chat/experiences`;
function body(data: unknown, method = 'POST') {
  return { method, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(data) };
}
export function experienceList(page: number, filters: Record<string, string>) {
  const params = new URLSearchParams({ ...filters, page: String(page) });
  return request<Page<Entry>>(`${root}?${params}`);
}
export function experienceSources(page: number, kind: string, runId = '') {
  const params = new URLSearchParams({ kind, page: String(page) });
  if (runId) params.set('runId', runId);
  return request<Page<Source>>(`${root}/sources?${params}`);
}
export const extractExperience = (ref: Reference) => request<Entry>(`${root}/extract`, body(ref));
export const addExperience = (content: Content, source?: Reference) => request<Entry>(root, body({ content, source }));
export const editExperience = (entry: Entry, content: Content) =>
  request<Entry>(`${root}/${entry.id}`, body({ version: entry.current.version, content }, 'PUT'));
export const removeExperience = (entry: Entry) =>
  request<undefined>(`${root}/${entry.id}?version=${entry.current.version}`, { method: 'DELETE' });
export const experienceHistory = (id: string) => request<Revision[]>(`${root}/${id}/history`);
export const readExperience = (id: string) => request<Entry>(`${root}/${id}`);
export function reviewExperience(
  entry: Entry,
  action: Decision,
  options: { note?: string; restoreVersion?: number; expiresAt?: string }
) {
  return request<Entry>(`${root}/${entry.id}/review`, body({ version: entry.current.version, action, ...options }));
}
export const retryExperience = (entry: Entry) =>
  request<undefined>(`${root}/${entry.id}/retry?version=${entry.current.version}`, body({}));
export const recallExperience = (question: string) => request<RecallResult>(`${root}/recall`, body({ question }));
