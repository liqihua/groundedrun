import { baseURL, jsonBody, request } from './local';
import type { Scope } from './local';

export type Role = 'READER' | 'EDITOR' | 'OWNER';
export interface Library {
  id: string;
  name: string;
  role: Role;
}
export interface Member {
  username: string;
  role: Role;
}
const root = `${baseURL}/libraries`;
const directory = (tenantId: string, workspaceId: string) =>
  `${root}?${new URLSearchParams({ tenantId, workspaceId })}`;
const target = ({ tenantId, workspaceId, libraryId }: Scope, action: string) =>
  `${root}/${libraryId}/${action}?${new URLSearchParams({ tenantId, workspaceId })}`;

export const resolveLibrary = (id: string) => request<Scope>(`${root}/${id}/scope`);
export const listLibraries = (tenant: string, space: string) => request<Library[]>(directory(tenant, space));
export const createLibrary = (tenant: string, space: string, name: string) =>
  request<Library>(directory(tenant, space), jsonBody('POST', { name }));
export const listMembers = (scope: Scope) => request<Member[]>(target(scope, 'members'));
export const saveMember = (scope: Scope, member: Member) =>
  request<undefined>(target(scope, 'members'), jsonBody('PUT', member));
export const removeMember = (scope: Scope, name: string) =>
  request<undefined>(target(scope, `members/${encodeURIComponent(name)}`), { method: 'DELETE' });
export const transferLibrary = (scope: Scope, username: string) =>
  request<undefined>(target(scope, 'owner'), jsonBody('PUT', { username }));
