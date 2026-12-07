import { getServiceBaseURL } from '@/utils/service';

export interface KnowledgeDocument {
  id: string;
  name: string;
  sourceType: string;
  sourceId: string;
  latestVersion: number;
  updatedAt: string;
}

export interface DocumentVersion {
  id: string;
  number: number;
  byteSize: number;
  createdAt: string;
}

export interface Chunk {
  id: string;
  heading: string;
  startOffset: number;
  endOffset: number;
}

interface Snapshot {
  version: DocumentVersion;
  storageKey: string;
  text: string;
  chunks: Chunk[];
}

interface ImportResult {
  documentId: string;
  versionId: string;
  number: number;
  reused: boolean;
}

const useProxy = import.meta.env.DEV && import.meta.env.VITE_HTTP_PROXY === 'Y';
const { baseURL } = getServiceBaseURL(import.meta.env, useProxy);
const documentsUrl = `${baseURL}/knowledge/documents`;

async function request<T>(url: string, options?: RequestInit): Promise<T> {
  const response = await fetch(url, options);
  if (!response.ok) {
    const problem = await response.json().catch(() => ({}));
    throw new Error(problem.detail || `请求失败（${response.status}）`);
  }
  return response.json();
}

export function listDocuments() {
  return request<KnowledgeDocument[]>(documentsUrl);
}

export function listVersions(id: string) {
  return request<DocumentVersion[]>(`${documentsUrl}/${id}/versions`);
}

export function readVersion(id: string, version: string) {
  return request<Snapshot>(`${documentsUrl}/${id}/versions/${version}`);
}

export function importDocument(file: File) {
  const form = new FormData();
  form.append('file', file);
  return request<ImportResult>(documentsUrl, { method: 'POST', body: form });
}
