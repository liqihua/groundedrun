import { apiFetch, baseURL, request } from './local';
import type { ExperienceHit, RecallResult } from './experience';
import type { SearchRanking, SearchTrace } from './retrieval';
import type { Feedback, Metrics, Span } from './quality';
import type { SourceLocation } from './knowledge';

export interface Evidence {
  ranking?: SearchRanking | null;
  number: number;
  excerpt?: string | null;
  score: number;
  text: string;
  source: {
    documentId: string;
    documentName: string;
    versionId: string;
    versionNumber: number;
    chunkId: string;
    ordinal: number;
    heading?: string;
    location?: SourceLocation | null;
  };
}

export interface ChatRun {
  feedback?: Feedback | null;
  runId: string;
  question: string;
  status: 'running' | 'completed' | 'insufficient' | 'failed';
  answer: string;
  citations: Evidence[];
}

export interface ThreadInfo {
  threadId: string;
  title: string;
}

export interface RewritePlan {
  status: 'applied' | 'unchanged' | 'invalid' | 'unavailable';
  queries: string[];
  contextTurns: number;
  ms: number;
}

export interface QuestionIntent {
  topic: string;
  subject: string;
  items: string[];
  intent: string;
  inherited: boolean;
  queries: string[];
}

export interface RunDetail {
  intent?: QuestionIntent | null;
  evaluation: boolean;
  metrics: Metrics;
  spans: Span[];
  experiences: ExperienceHit[];
  rewrite?: RewritePlan | null;
  run: ChatRun & { model: string; createdAt: string };
  searches: { step: number; query: string; hits: Evidence[]; trace?: SearchTrace | null; finishedAt: string | null }[];
}

type StreamEvent =
  | { type: 'started'; data: { runId: string } }
  | { type: 'experience'; data: { status: RecallResult['status']; count: number } }
  | { type: 'rewriting'; data: object }
  | { type: 'rewrite'; data: RewritePlan }
  | { type: 'search'; data: { query: string } }
  | { type: 'delta'; data: { text: string } }
  | { type: 'reset'; data: object }
  | { type: 'done'; data: Pick<ChatRun, 'runId' | 'answer' | 'status' | 'citations'> }
  | { type: 'failed'; data: { message: string; runId: string } };

const chatUrl = `${baseURL}/chat`;

export function listThreads() {
  return request<ThreadInfo[]>(`${chatUrl}/threads`);
}

export function readThread(id: string) {
  return request<ChatRun[]>(`${chatUrl}/threads/${id}`);
}

export function readRun(id: string) {
  return request<RunDetail>(`${chatUrl}/runs/${id}`);
}

export async function ask(
  {
    thread,
    question,
    signal,
    rerank,
    rewrite,
    experience
  }: {
    thread: string;
    question: string;
    signal: AbortSignal;
    rerank?: boolean;
    rewrite?: boolean;
    experience?: boolean;
  },
  receive: (event: StreamEvent) => void
) {
  const response = await apiFetch(`${chatUrl}/threads/${thread}/runs`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream, application/problem+json' },
    body: JSON.stringify({ question, rerank, rewrite, experience }),
    signal
  });
  if (!response.ok || !response.body) {
    const problem = await response.json().catch(() => ({}));
    throw new Error(problem.detail || `问答请求失败（${response.status}）`);
  }
  const reader = response.body.pipeThrough(new TextDecoderStream()).getReader();
  let buffer = '';
  let finished = false;
  try {
    while (!finished) {
      // eslint-disable-next-line no-await-in-loop -- Each SSE frame may continue the previous read.
      const { done, value } = await reader.read();
      if (done) break;
      buffer += value;
      const frames = buffer.split(/\r?\n\r?\n/);
      buffer = frames.pop() || '';
      for (const frame of frames) {
        const lines = frame.split(/\r?\n/);
        const type = lines
          .find(line => line.startsWith('event:'))
          ?.slice(6)
          .trim();
        if (type) {
          const payload = lines
            .filter(line => line.startsWith('data:'))
            .map(line => line.slice(5))
            .join('\n');
          receive({ type, data: JSON.parse(payload) } as StreamEvent);
          finished = type === 'done' || type === 'failed';
        }
        if (finished) break;
      }
    }
    if (!finished) throw new Error('连接中断，正在重新读取运行记录。');
  } finally {
    reader.releaseLock();
  }
}
