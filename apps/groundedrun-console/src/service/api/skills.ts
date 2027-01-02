import type { Role } from './libraries';
import { apiFetch, baseURL, jsonBody, request } from './local';

export interface SkillBinding {
  id: string;
  name: string;
  version: number;
  description: string;
  keywords: string[];
  role: Role;
  revision: string;
}

export interface SkillVersion extends SkillBinding {
  skillId: string;
  tags: string[];
  author: string;
  createdAt: string;
  status: 'PENDING' | 'APPROVED' | 'REJECTED';
  note: string | null;
  reviewer: string | null;
  reviewedAt: string | null;
  canReview: boolean;
  active: boolean;
  digest: string;
  zip: boolean;
}

const root = `${baseURL}/chat/agent/skills`;

export function skillApi(signal: AbortSignal) {
  return {
    list: () => request<SkillVersion[]>(root, { signal }),
    preview: (id: string) => request<{ instructions: string; manifest: string }>(`${root}/${id}`, { signal }),
    upload(file: File) {
      const body = new FormData();
      body.append('file', file);
      return request<{ id: string }>(root, { method: 'POST', body, signal });
    },
    review: (id: string, approved: boolean, note: string) =>
      request<undefined>(`${root}/${id}/review`, { ...jsonBody('POST', { approved, note }), signal }),
    activate: (s: SkillVersion, role: Role | null) =>
      request<undefined>(`${root}/${s.skillId}/activation`, {
        ...jsonBody('PUT', { revision: s.revision, role, versionId: role ? s.id : null }),
        signal
      }),
    async download(id: string) {
      const response = await apiFetch(`${root}/${id}/download`, { signal });
      if (!response.ok) throw new Error('下载失败，请检查当前权限');
      const file = await response.blob();
      signal.throwIfAborted();
      return file;
    }
  };
}
