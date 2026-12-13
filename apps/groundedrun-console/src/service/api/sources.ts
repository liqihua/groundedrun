import { baseURL, request } from './local';

export interface SourceForm {
  kind: 'github' | 'yuque';
  name: string;
  repository: string;
  path: string;
  enabled: boolean;
  intervalMinutes: number;
  token: string;
  clearToken: boolean;
}

export interface KnowledgeSource extends Omit<SourceForm, 'token' | 'clearToken'> {
  id: string;
  documents: number;
  hasToken: boolean;
  nextRunAt: string | null;
  lastRunAt: string | null;
  status: SyncRun['status'] | null;
}

export interface SyncRun {
  id: string;
  triggerType: 'manual' | 'scheduled' | 'retry' | 'recovery';
  requestedBy: string | null;
  status: 'queued' | 'running' | 'failed' | 'success';
  createdAt: string;
  finishedAt: string | null;
  added: number;
  updated: number;
  skipped: number;
  hidden: number;
  failures: number;
  error: string | null;
}

const root = baseURL + '/knowledge/sources';

export function listSources() {
  return request<KnowledgeSource[]>(root);
}

export function sourceRuns(id: string) {
  return request<SyncRun[]>(root + '/' + id + '/runs');
}

export function submitSource(form: SourceForm, id?: string, test = false) {
  const url = id ? root + '/' + id : root;
  return request<{ id?: string; documents?: number }>(test ? url + '/test' : url, {
    method: id && !test ? 'PUT' : 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(form)
  });
}

export function startSync(id: string, retry?: string) {
  const action = retry ? '/runs/' + retry + '/retry' : '/sync';
  return request<{ runId: string }>(root + '/' + id + action, { method: 'POST' });
}
