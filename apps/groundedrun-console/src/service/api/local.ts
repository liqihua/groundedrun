import { getServiceBaseURL } from '@/utils/service';

const useProxy = import.meta.env.DEV && import.meta.env.VITE_HTTP_PROXY === 'Y';
export const { baseURL } = getServiceBaseURL(import.meta.env, useProxy);

export interface Scope {
  tenantId: string;
  workspaceId: string;
  libraryId: string;
}

// One validated selection per browser tab. Never retarget an in-flight request from location.search.
let page = new AbortController();
let account = '';
let selection: Scope | undefined;

export function beginPage(user = '') {
  page.abort();
  page = new AbortController();
  account = user;
  selection = undefined;
  return page.signal;
}

export function bindLibrary(scope: Scope) {
  selection = { ...scope };
}

export function scopeQuery() {
  if (!selection) throw new Error('请先选择有权访问的知识库');
  return { ...selection };
}

export function threadKey() {
  const { tenantId, workspaceId, libraryId } = scopeQuery();
  return `groundedrun.chat.thread.${account}.${tenantId}.${workspaceId}.${libraryId}`;
}

export function clearSelections() {
  beginPage();
  for (const store of [sessionStorage, localStorage]) {
    Object.keys(store)
      .filter(key => key.startsWith('groundedrun.chat.thread.') || key.startsWith('groundedrun.library.'))
      .forEach(key => store.removeItem(key));
  }
}

export function scopedUrl(url: string) {
  const scoped = new URL(url, location.origin);
  for (const [key, value] of Object.entries(scopeQuery())) scoped.searchParams.set(key, value);
  return scoped.toString();
}

export class ApiError extends Error {
  constructor(
    readonly status: number,
    message: string
  ) {
    super(message);
  }
}

export async function apiFetch(url: string, options: RequestInit = {}) {
  const scoped = url.startsWith(`${baseURL}/knowledge/`) || url.startsWith(`${baseURL}/chat/`);
  const headers = new Headers(options.headers);
  if (options.method && options.method !== 'GET') headers.set('X-GroundedRun', '1');
  if (account) headers.set('X-GroundedRun-User', account);
  const signal = options.signal ? AbortSignal.any([page.signal, options.signal]) : page.signal;
  const response = await fetch(scoped ? scopedUrl(url) : url, {
    ...options,
    signal,
    headers,
    credentials: 'same-origin'
  });
  signal.throwIfAborted();
  if ((response.status === 403 || response.status === 404) && scoped)
    window.dispatchEvent(new Event('groundedrun:access-changed'));
  if (response.status === 401 && account) window.dispatchEvent(new Event('groundedrun:session-expired'));
  return response;
}

export async function request<T>(url: string, options?: RequestInit): Promise<T> {
  const { signal } = page;
  const response = await apiFetch(url, options);
  if (!response.ok) {
    const problem = await response.json().catch(() => ({}));
    signal.throwIfAborted();
    throw new ApiError(response.status, problem.detail || `请求失败（${response.status}）`);
  }
  const payload = await response.text();
  signal.throwIfAborted();
  return (payload ? JSON.parse(payload) : undefined) as T;
}

export function jsonBody(method: 'POST' | 'PUT', value: unknown) {
  return { method, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(value) };
}
