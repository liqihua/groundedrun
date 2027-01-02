import type { Usage } from './traces';
import { baseURL, jsonBody, request } from './local';
import { strategies } from './evaluation';
import type { Strategy } from './evaluation';

export interface Task {
  task: string;
  steps: { tool: string; contains: string }[];
}
interface EvidenceTarget {
  id: string;
  rank: number | null;
  reviewed: boolean;
  accepted: boolean;
  cited: boolean;
}
export interface Review {
  revision: number;
  correct: boolean;
  supported: boolean[];
  note: string;
}
export interface Trial {
  position: number;
  runId: string;
  arm: string;
  status: string;
  fallback: boolean;
  abstain: boolean;
  proof: { targets: EvidenceTarget[]; ndcg10: number | null } | null;
  references: number;
  review: (Review & { reviewedAt: string }) | null;
  task: Task | null;
  grade: {
    passed: boolean;
    steps: { tool: string; status: string; matched: boolean; count: number; durationMs: number }[];
  } | null;
  usage: Usage;
}
export interface Side {
  arm: string;
  count: number;
  errors: number;
  fallbacks: number;
  labeled: number;
  answerable: number;
  pending: number;
  references: number;
  abstentions: number;
  falseAnswers: number;
  falseRefusals: number;
  recall5: number | null;
  recall10: number | null;
  recall20: number | null;
  ndcg10: number | null;
  reviewed: number | null;
  accepted: number | null;
  cited: number | null;
  accuracy: number | null;
  citationAccuracy: number | null;
  completion: number | null;
  totals: {
    calls: number;
    inputTokens: number;
    outputTokens: number;
    embeddings: number;
    blocked: number;
    cost: string;
    unknown: number;
  };
}
export interface Center {
  complete: boolean;
  tasks: Task[];
  rows: Trial[];
  sides: Side[];
}
export interface Limits {
  qualityDrop: number;
  tokenGrowth: number;
  costGrowth: number;
  callGrowth: number;
}
export interface Regression {
  status: 'passed' | 'failed' | 'inconclusive';
  reasons: string[];
  baseline: Side;
  candidate: Side;
  changes: {
    position: number;
    baselinePosition: number;
    baselineRevision: number;
    revision: number;
    regressed: boolean;
    calls: number;
    tokens: number | null;
    cost: string | null;
  }[];
}
const root = `${baseURL}/chat/evaluation/jobs`;
export const startAgentBenchmark = (datasetId: string, agentTasks: Task[]) =>
  request<{ id: string }>(root, jsonBody('POST', { datasetId, agentTasks }));
export const fetchCenter = (job: string, signal?: AbortSignal) => request<Center>(`${root}/${job}/center`, { signal });
export const recentReviews = (job: string, position: number) =>
  request<(Review & { reviewedAt: string })[]>(`${root}/${job}/reviews/${position}`);
export const judge = (job: string, position: number, data: Review) =>
  request<Review>(`${root}/${job}/reviews/${position}`, jsonBody('PUT', data));
export const compareArms = (
  job: string,
  input: Limits & { baselineJob: string; baseline: string; candidate: string }
) => request<Regression>(`${root}/${job}/compare`, jsonBody('POST', input));
export function armLabel(arm: string) {
  if (arm === 'auto') return '自动模式';
  if (arm === 'economy') return '零聊天调用预算';
  const [strategy, extra] = arm.split('+');
  return strategies[strategy as Strategy] + (extra ? ' · 经验开启' : '');
}
