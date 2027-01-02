import { baseURL, jsonBody, request } from './local';

export interface Provider {
  id: string;
  protocol: 'OLLAMA' | 'OPENAI';
  credential: boolean;
  ready: boolean;
  models: string[];
}

export interface ModelPolicy {
  revision: string;
  provider: string;
  model: string;
  enabled: boolean;
  inputPrice: number;
  outputPrice: number;
  callLimit: number | null;
  tokenLimit: number | null;
  costLimit: number | null;
}

interface Settings {
  policy: ModelPolicy;
  providers: Provider[];
}

interface Counts {
  calls: number;
  missing: number;
  inputTokens: number;
  outputTokens: number;
  cost: number;
}

export interface Report {
  month: string;
  totals: Counts & { running: number; failed: number; blocked: number };
  groups: (Counts & { provider: string; model: string; purpose: string })[];
  recent: {
    startedAt: string;
    provider: string;
    model: string;
    purpose: string;
    status: string;
    reason: string | null;
    inputTokens: number | null;
    outputTokens: number | null;
    inputPrice: number;
    outputPrice: number;
    cost: number | null;
  }[];
}

export function workspaceModels(tenant: string, workspace: string, signal: AbortSignal) {
  const path = `${baseURL}/tenants/${tenant}/workspaces/${workspace}/models`;
  return {
    read: () => request<Settings>(path, { signal }),
    save: (policy: ModelPolicy) => request<Settings>(path, { ...jsonBody('PUT', policy), signal }),
    test: (revision: string) => request<undefined>(`${path}/test`, { ...jsonBody('POST', { revision }), signal }),
    usage: (month: string) => request<Report>(`${path}/usage?month=${encodeURIComponent(month)}`, { signal })
  };
}
