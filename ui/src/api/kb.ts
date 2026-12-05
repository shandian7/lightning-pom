import {
  DEFAULT_PAGE_SIZE,
  answered,
  call,
  classify,
  isFailure,
  jsonOrFail,
  pageUrl,
  post,
  write,
  type Failure,
  type Page,
} from './core';

export interface KbDocumentView {
  id: string;
  title: string;
  sourceType: string;
  sourceRef: string | null;
  chunkCount: number;
  createdBy: string;
  createdAt: string;
  updatedAt: string;
}

export interface KbHitView {
  rank: number;
  documentId: string;
  title: string;
  sourceType: string;
  heading: string | null;
  content: string;
  score: number;
  ordinal: number;
}

export interface KbSearchView {
  mode: string;
  tookMillis: number;
  hitCount: number;
  hits: KbHitView[];
}

export async function listKbDocuments(
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<KbDocumentView> | Failure> {
  const response = await call(pageUrl('/api/v1/kb/documents', current, size));
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const parsed = await jsonOrFail(response);
  if (isFailure(parsed)) {
    return parsed;
  }
  return parsed as Page<KbDocumentView>;
}

export async function ingestKbDocument(body: {
  title: string;
  sourceType: string;
  sourceRef: string;
  content: string;
}): Promise<KbDocumentView | Failure> {
  const response = await post('/api/v1/kb/documents', body);
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const parsed = await jsonOrFail(response);
  if (isFailure(parsed)) {
    return parsed;
  }
  return parsed as KbDocumentView;
}

export async function deleteKbDocument(id: string): Promise<true | Failure> {
  const response = await write('DELETE', `/api/v1/kb/documents/${id}`);
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  return true;
}

export async function searchKb(
  query: string,
  mode: 'VECTOR' | 'FULLTEXT' | 'HYBRID',
  topK: number,
): Promise<KbSearchView | Failure> {
  const response = await post('/api/v1/kb/search', { query, mode, topK });
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const parsed = await jsonOrFail(response);
  if (isFailure(parsed)) {
    return parsed;
  }
  return parsed as KbSearchView;
}
