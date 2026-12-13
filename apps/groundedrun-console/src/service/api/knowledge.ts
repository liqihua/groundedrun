import type { SearchMode, SearchRanking, SearchTrace } from './retrieval';
import { baseURL, request, scopedUrl } from './local';

export type ParseState = 'legacy' | 'pending' | 'ready' | 'failed';
export type SourceLocation =
  | { type: 'text' }
  | { type: 'pdf'; page: number }
  | { type: 'word'; headingPath: string; paragraph: number }
  | { type: 'excel'; sheet: string; range: string };

export function locationLabel(location?: SourceLocation | null, heading = '') {
  switch (location?.type) {
    case 'pdf':
      return `第 ${location.page} 页`;
    case 'word':
      return [location.headingPath, `第 ${location.paragraph} 段`].filter(Boolean).join(' · ');
    case 'excel':
      return `${location.sheet} · ${location.range}`;
    default:
      return heading;
  }
}

export interface KnowledgeDocument {
  id: string;
  name: string;
  withdrawnAt: string | null;
  withdrawnBy: string | null;
  sourceType: string;
  sourceId: string;
  sourceName: string | null;
  latestVersion: number;
  indexState: 'pending' | 'ready' | 'failed';
  searchableVersion: number | null;
  updatedAt: string;
  indexedCount: number;
  totalChunks: number;
  indexError: string | null;
  parseState: ParseState;
  parseError: string | null;
}

export interface DocumentVersion {
  id: string;
  number: number;
  byteSize: number;
  originalName: string;
  storageBackend: string;
  parseState: ParseState;
  parseError: string | null;
  createdAt: string;
}

export interface Chunk {
  id: string;
  heading: string;
  location: SourceLocation;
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
  form.append('file', file);
  const url = documentId ? `${documentsUrl}/${documentId}/versions` : `${documentsUrl}?createOnly=true`;
  return request<ImportResult>(url, { method: 'POST', body: form });
}

export interface SearchHit {
  ranking: SearchRanking;
  chunkId: string;
  text: string;
  score: number;
  source: {
    documentId: string;
    documentName: string;
    versionId: string;
    versionNumber: number;
    ordinal: number;
    location: SourceLocation;
    heading: string;
  };
}

export function searchLibrary(question: string, mode: SearchMode) {
  return request<{ hits: SearchHit[]; trace: SearchTrace }>(`${baseURL}/knowledge/search?explain=true`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ question, mode })
  });
}

export function retryIndex(documentId: string, versionId: string) {
  return request<{ indexState: string }>(`${documentsUrl}/${documentId}/versions/${versionId}/retry-index`, {
    method: 'POST'
  });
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
  return request(`${documentsUrl}/index-status/retry`, { method: 'POST' });
}

export function withdrawDocument(id: string) {
  return request<undefined>(`${documentsUrl}/${id}/withdraw`, { method: 'POST' });
}

export function retryParse(id: string, version: string) {
  return request<undefined>(`${documentsUrl}/${id}/versions/${version}/retry-parse`, { method: 'POST' });
}

export function pdfPageUrl(id: string, version: string, page: number) {
  const url = scopedUrl(`${documentsUrl}/${id}/versions/${version}/pdf`);
  return `${url}#page=${page}`;
}
