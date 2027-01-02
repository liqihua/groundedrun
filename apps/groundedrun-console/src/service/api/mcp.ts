import type { Role } from './libraries';
import { baseURL, jsonBody, request } from './local';

export interface McpTool {
  id: string;
  name: string;
  alias: string;
  description: string;
  inputSchema: Record<string, unknown>;
  blocked: string | null;
  grants: { libraryId: string; role: Role }[];
}
export interface McpServer {
  id: string;
  provider: string;
  enabled: boolean;
  ready: boolean;
  revision: string;
  syncedAt: string;
  tools: McpTool[];
}
export interface McpDirectory {
  providers: { id: string; credential: boolean; ready: boolean }[];
  libraries: { id: string; name: string }[];
  servers: McpServer[];
}
export function mcpApi(tenant: string, space: string, signal: AbortSignal) {
  const root = `${baseURL}/tenants/${tenant}/workspaces/${space}/mcp`;
  const send = (path: string, method: 'PUT' | 'POST', body: unknown) =>
    request<McpDirectory>(path, { ...jsonBody(method, body), signal });
  return {
    list: () => request<McpDirectory>(root, { signal }),
    register: (provider: string) => send(root, 'POST', { provider }),
    test: (s: McpServer) =>
      request<{ tools: number }>(`${root}/${s.id}/test`, { ...jsonBody('POST', { revision: s.revision }), signal }),
    sync: (s: McpServer) => send(`${root}/${s.id}/sync`, 'POST', { revision: s.revision }),
    toggle: (s: McpServer) => send(`${root}/${s.id}`, 'PUT', { revision: s.revision, enabled: !s.enabled }),
    remove: (s: McpServer) =>
      request<McpDirectory>(`${root}/${s.id}?revision=${s.revision}`, { method: 'DELETE', signal }),
    grant: (s: McpServer, t: McpTool, change: { libraryId: string; role: Role | null }) =>
      send(`${root}/${s.id}/tools/${t.id}/grant`, 'PUT', { revision: s.revision, ...change })
  };
}
