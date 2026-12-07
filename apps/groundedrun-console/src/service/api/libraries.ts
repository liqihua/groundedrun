import { baseURL, request } from "./local";
export type Role = "READER" | "EDITOR" | "OWNER";
export interface Library {
  id: string;
  name: string;
  role: Role;
}
export interface Member {
  username: string;
  role: Role;
}
const url = baseURL + "/libraries";
function body(method: string, value: unknown): RequestInit {
  return {
    method,
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(value),
  };
}
export const listLibraries = () => request<Library[]>(url);
export const createLibrary = (name: string) =>
  request<Library>(url, body("POST", { name }));
export const listMembers = (id: string) =>
  request<Member[]>(`${url}/${id}/members`);
export const saveMember = (id: string, member: Member) =>
  request<void>(`${url}/${id}/members`, body("PUT", member));
export const removeMember = (id: string, name: string) =>
  request<void>(`${url}/${id}/members/${encodeURIComponent(name)}`, {
    method: "DELETE",
  });
