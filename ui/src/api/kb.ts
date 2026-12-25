// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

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
import type { ApiCallPath } from './routes';

export interface KbDatasetView {
  id: string;
  name: string;
  description: string | null;
  topK: number;
  scoreThreshold: number;
  status: string;
  createdBy: string;
  createdAt: string;
  updatedAt: string;
}

export interface KbDocumentView {
  id: string;
  datasetId: string | null;
  title: string;
  sourceType: string;
  sourceRef: string | null;
  chunkCount: number;
  createdBy: string;
  createdAt: string;
  updatedAt: string;
}

export interface KbChunkView {
  id: string;
  ordinal: number;
  heading: string | null;
  content: string;
  tokenCount: number;
}

export interface KbHitView {
  rank: number;
  documentId: string;
  datasetId: string | null;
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

function withDataset(url: string, datasetId?: string | null): ApiCallPath {
  return (
    datasetId
      ? `${url}${url.includes('?') ? '&' : '?'}datasetId=${encodeURIComponent(datasetId)}`
      : url
  ) as ApiCallPath;
}

async function answer(response: Response | Failure): Promise<Failure | Response> {
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  return response;
}

async function jsonBody(response: Response | Failure): Promise<unknown | Failure> {
  if (isFailure(response)) {
    return response;
  }
  return jsonOrFail(response);
}

export async function listKbDatasets(status?: string): Promise<KbDatasetView[] | Failure> {
  const url = (
    status ? `/api/v1/kb/datasets?status=${encodeURIComponent(status)}` : '/api/v1/kb/datasets'
  ) as ApiCallPath;
  const response = await answer(await call(url));
  const parsed = await jsonBody(response);
  return isFailure(parsed) ? parsed : (parsed as KbDatasetView[]);
}

export async function createKbDataset(body: {
  name: string;
  description?: string | null;
  topK?: number;
  scoreThreshold?: number;
}): Promise<KbDatasetView | Failure> {
  const parsed = await jsonBody(
    await answer(await post('/api/v1/kb/datasets' as ApiCallPath, body)),
  );
  return isFailure(parsed) ? parsed : (parsed as KbDatasetView);
}

export async function updateKbDataset(
  id: string,
  body: { name: string; description?: string | null; topK?: number; scoreThreshold?: number },
): Promise<KbDatasetView | Failure> {
  const parsed = await jsonBody(
    await answer(await write('PUT', `/api/v1/kb/datasets/${id}` as ApiCallPath, body)),
  );
  return isFailure(parsed) ? parsed : (parsed as KbDatasetView);
}

export async function archiveKbDataset(id: string): Promise<true | Failure> {
  const response = await answer(await write('DELETE', `/api/v1/kb/datasets/${id}` as ApiCallPath));
  return isFailure(response) ? response : true;
}

export async function listKbDocuments(
  current = 1,
  size = DEFAULT_PAGE_SIZE,
  datasetId?: string | null,
): Promise<Page<KbDocumentView> | Failure> {
  const url = withDataset(pageUrl('/api/v1/kb/documents', current, size), datasetId);
  const parsed = await jsonBody(await answer(await call(url)));
  return isFailure(parsed) ? parsed : (parsed as Page<KbDocumentView>);
}

export async function listKbChunks(documentId: string): Promise<KbChunkView[] | Failure> {
  const parsed = await jsonBody(
    await answer(await call(`/api/v1/kb/documents/${documentId}/chunks` as ApiCallPath)),
  );
  return isFailure(parsed) ? parsed : (parsed as KbChunkView[]);
}

export async function ingestKbDocument(body: {
  title: string;
  sourceType: string;
  sourceRef: string;
  content: string;
  datasetId?: string | null;
}): Promise<KbDocumentView | Failure> {
  const parsed = await jsonBody(
    await answer(await post('/api/v1/kb/documents' as ApiCallPath, body)),
  );
  return isFailure(parsed) ? parsed : (parsed as KbDocumentView);
}

export async function deleteKbDocument(id: string): Promise<true | Failure> {
  const response = await answer(await write('DELETE', `/api/v1/kb/documents/${id}` as ApiCallPath));
  return isFailure(response) ? response : true;
}

export async function searchKb(
  query: string,
  mode: 'VECTOR' | 'FULLTEXT' | 'HYBRID',
  topK: number,
  datasetId?: string | null,
): Promise<KbSearchView | Failure> {
  const parsed = await jsonBody(
    await answer(await post('/api/v1/kb/search' as ApiCallPath, { query, mode, topK, datasetId })),
  );
  return isFailure(parsed) ? parsed : (parsed as KbSearchView);
}
