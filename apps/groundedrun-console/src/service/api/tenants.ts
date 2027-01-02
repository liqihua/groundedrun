import { baseURL, jsonBody, request } from './local';

export type TenantRole = 'TENANT_ADMIN' | 'TENANT_MEMBER';
export type WorkspaceRole = 'WORKSPACE_ADMIN' | 'WORKSPACE_MEMBER';
export interface Named {
  id: string;
  name: string;
}
export interface Tenant extends Named {
  role: TenantRole;
}
export interface Workspace extends Named {
  role: WorkspaceRole;
}
export interface Organization extends Named {
  active: boolean;
}
export interface SpaceEntry extends Named {
  archived: boolean;
}
export interface TenantMember {
  username: string;
  role: TenantRole;
}
export interface SpaceMember {
  username: string;
  role: WorkspaceRole;
}

const platform = `${baseURL}/platform/tenants`;
const tenants = `${baseURL}/tenants`;
const members = (id: string) => `${tenants}/${id}/members`;
const spaces = (id: string) => `${tenants}/${id}/workspaces`;
const spaceMembers = (t: string, w: string) => `${spaces(t)}/${w}/members`;

export const listTenants = () => request<Tenant[]>(tenants);
export const listSpaces = (id: string) => request<Workspace[]>(spaces(id));
export const allTenants = () => request<Organization[]>(platform);
export const createTenant = (name: string, administrator: string) =>
  request<Organization>(platform, jsonBody('POST', { name, administrator }));
export const setTenantState = (id: string, active: boolean) =>
  request<undefined>(`${platform}/${id}/state`, jsonBody('PUT', { active }));
export const appoint = (id: string, user: string) =>
  request<undefined>(`${platform}/${id}/administrators/${encodeURIComponent(user)}`, { method: 'PUT' });
export const tenantMembers = (id: string) => request<TenantMember[]>(members(id));
export const joinTenant = (id: string, username: string, role: TenantRole) =>
  request<undefined>(members(id), jsonBody('POST', { username, role }));
export const changeTenantRole = (id: string, user: string, role: TenantRole) =>
  request<undefined>(`${members(id)}/${encodeURIComponent(user)}`, jsonBody('PUT', { role }));
export const leaveTenant = (id: string, user: string) =>
  request<undefined>(`${members(id)}/${encodeURIComponent(user)}`, { method: 'DELETE' });
export const spaceDirectory = (t: string) => request<SpaceEntry[]>(`${spaces(t)}/manage`);
export const createSpace = (t: string, name: string, administrator: string) =>
  request<SpaceEntry>(spaces(t), jsonBody('POST', { name, administrator }));
export const renameSpace = (t: string, w: string, name: string) =>
  request<undefined>(`${spaces(t)}/${w}`, jsonBody('PUT', { name }));
export const archiveSpace = (t: string, w: string, archived: boolean) =>
  request<undefined>(`${spaces(t)}/${w}/state`, jsonBody('PUT', { archived }));
export const listSpaceMembers = (t: string, w: string) => request<SpaceMember[]>(spaceMembers(t, w));
export const grantSpace = (t: string, w: string, { username: user, role }: SpaceMember) =>
  request<undefined>(`${spaceMembers(t, w)}/${encodeURIComponent(user)}`, jsonBody('PUT', { role }));
export const leaveSpace = (t: string, w: string, user: string) =>
  request<undefined>(`${spaceMembers(t, w)}/${encodeURIComponent(user)}`, { method: 'DELETE' });

export function displayName(entry: Named, options: Named[]) {
  return options.some(other => other.id !== entry.id && other.name === entry.name)
    ? `${entry.name} · ${entry.id.slice(0, 8)}`
    : entry.name;
}
