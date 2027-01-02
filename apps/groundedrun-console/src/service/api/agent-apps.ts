import type { SkillBinding } from './skills';
import { baseURL, jsonBody, request } from './local';

export interface AgentDefinition {
  name: string;
  provider: string;
  model: string;
  prompt: string;
  variables: Record<string, string>;
  skills?: string[];
  tools: string[];
}
export interface AgentTarget {
  id: string;
  publication?: string;
  draftRevision?: string;
}
export interface PublishedAgent {
  id: string;
  publication: string;
  name: string;
  version: number;
  tools: string[];
  externalTools: string[];
}
export interface Studio {
  skills: SkillBinding[];
  remote: { alias: string; provider: string; name: string; description: string; role: string }[];
  library: string;
  binding: { provider: string; model: string; enabled: boolean };
  apps: { id: string; name: string; draft: number; live: number | null }[];
}
export type ReleaseAction = 'PUBLISH' | 'OFFLINE' | 'ROLLBACK';
export interface AgentDetail {
  id: string;
  revision: string;
  draft: number;
  live: number | null;
  definition: AgentDefinition;
  versions: { number: number; author: string; createdAt: string; published: boolean }[];
  releases: { action: ReleaseAction; version: number | null; actor: string; createdAt: string }[];
}
const root = `${baseURL}/chat/agent/apps`;
export const publishedAgents = () => request<PublishedAgent[]>(root);
export const agentStudio = () => request<Studio>(`${root}/manage`);
export const agentDetail = (id: string) => request<AgentDetail>(`${root}/${id}`);
export const agentVersion = (id: string, version: number) =>
  request<AgentDefinition>(`${root}/${id}/versions/${version}`);
export const saveAgent = (definition: AgentDefinition, current?: AgentDetail) =>
  current
    ? request<AgentDetail>(`${root}/${current.id}`, jsonBody('PUT', { revision: current.revision, definition }))
    : request<AgentDetail>(root, jsonBody('POST', definition));
export const releaseAgent = (current: AgentDetail, action: ReleaseAction, version: number | null) =>
  request<AgentDetail>(
    `${root}/${current.id}/releases`,
    jsonBody('POST', { revision: current.revision, action, version })
  );
