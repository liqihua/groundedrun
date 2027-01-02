import { baseURL, jsonBody, request } from './local';

export interface MemoryTarget {
  appId?: string;
  publication?: string;
  threadId?: string;
}

export interface MemoryEntry {
  id: string;
  revision: string;
  kind: 'FACT' | 'SUMMARY';
  title: string;
  body: string;
  turns: number;
  enabled: boolean;
  available: boolean;
  expiresAt: string | null;
  updatedAt: string;
}

export interface MemoryHit {
  entry: MemoryEntry;
  score: number;
  reason: string;
}

export function memoryApi(target: MemoryTarget, signal: AbortSignal) {
  const params = new URLSearchParams();
  for (const [key, value] of Object.entries(target)) {
    if (value) params.set(key, value);
  }
  function send<T = void>(path = '', options: RequestInit = {}) {
    return request<T>(`${baseURL}/chat/memories${path}?${params}`, { ...options, signal, cache: 'no-store' });
  }
  return {
    list: () => send<MemoryEntry[]>(),
    save(value: Pick<MemoryEntry, 'title' | 'body' | 'expiresAt'>, current?: MemoryEntry) {
      const data = { ...value, revision: current?.revision };
      return current ? send(`/${current.id}`, jsonBody('PUT', data)) : send('', jsonBody('POST', data));
    },
    summarize: (expiresAt: string | null, revision?: string) =>
      send('/summary', jsonBody('POST', { expiresAt, revision })),
    preview: (query: string) => send<MemoryHit[]>('/preview', jsonBody('POST', { query })),
    toggle: (item: MemoryEntry) =>
      send(`/${item.id}/state`, jsonBody('PUT', { enabled: !item.enabled, revision: item.revision })),
    remove(item: MemoryEntry) {
      params.set('revision', item.revision);
      return send(`/${item.id}`, { method: 'DELETE' });
    }
  };
}
