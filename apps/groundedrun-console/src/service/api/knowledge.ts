import { baseURL, request, scopedUrl } from "./local";

export interface KnowledgeDocument {
  id: string;
  name: string;
  withdrawnAt: string | null;
  withdrawnBy: string | null;
  sourceType: string;
  sourceId: string;
  latestVersion: number;
  indexState: "pending" | "ready" | "failed";
  searchableVersion: number | null;
  updatedAt: string;
  indexedCount: number;
  totalChunks: number;
  indexError: string | null;
}

export interface DocumentVersion {
  id: string;
  number: number;
  byteSize: number;
  originalName: string;
  storageBackend: string;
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

const documentsUrl = `${baseURL}/knowledge/documents`;

export function listDocuments() {
  return request<KnowledgeDocument[]>(documentsUrl);
}

export function listVersions(id: string) {
  return request<DocumentVersion[]>(`${documentsUrl}/${id}/versions`);
}

export function readVersion(id: string, version: string) {
  return request<Snapshot>(`${documentsUrl}/${id}/versions/${version}`);
}

export function importDocument(file: File, documentId?: string) {
  const form = new FormData();
  form.append("file", file);
  const url = documentId
    ? `${documentsUrl}/${documentId}/versions`
    : `${documentsUrl}?createOnly=true`;
  return request<ImportResult>(url, { method: "POST", body: form });
}

export interface SearchHit {
  chunkId: string;
  text: string;
  score: number;
  source: {
    documentId: string;
    documentName: string;
    versionId: string;
    versionNumber: number;
    ordinal: number;
    heading: string;
  };
}

export function searchLibrary(question: string) {
  return request<SearchHit[]>(`${baseURL}/knowledge/search`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ question }),
  });
}

export function retryIndex(documentId: string, versionId: string) {
  return request<{ indexState: string }>(
    `${documentsUrl}/${documentId}/versions/${versionId}/retry-index`,
    {
      method: "POST",
    },
  );
}

export function originalUrl(id: string, version: string) {
  return scopedUrl(`${documentsUrl}/${id}/versions/${version}/original`);
}

export function readIndexStatus() {
  return request<{
    active: string;
    target: string;
    pending: number;
    failed: number;
  }>(`${documentsUrl}/index-status`);
}

export function retryTargetIndexes() {
  return request(`${documentsUrl}/index-status/retry`, { method: "POST" });
}

export function withdrawDocument(id: string) {
  return request<void>(`${documentsUrl}/${id}/withdraw`, { method: "POST" });
}
