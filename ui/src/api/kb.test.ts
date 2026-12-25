// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  archiveKbDataset,
  createKbDataset,
  deleteKbDocument,
  ingestKbDocument,
  listKbChunks,
  listKbDatasets,
  listKbDocuments,
  searchKb,
  updateKbDataset,
} from './kb';
import { isFailure } from './core';

/**
 * The console's knowledge-base door. Every function here is a thin wrapper over the shared core, so the
 * things worth pinning are the contract paths and bodies it builds and the promise that a refusal comes
 * back as a classified failure rather than a parsed document. A wrong path here would talk to no endpoint;
 * a swallowed failure would render an error page as a document list.
 */

const calls: { url: string; method: string; body: string | null }[] = [];
let answer: (url: string, init?: RequestInit) => Promise<Response>;

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

beforeEach(() => {
  calls.length = 0;
  answer = async (url) =>
    url === '/api/v1/csrf' ? json({ token: 'csrf', headerName: 'X-CSRF' }) : json({});
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string | URL, init?: RequestInit) => {
      const text = String(url);
      calls.push({
        url: text,
        method: init?.method ?? 'GET',
        body: init?.body ? String(init.body) : null,
      });
      return answer(text, init);
    }),
  );
});

afterEach(() => vi.unstubAllGlobals());

describe('knowledge-base reads and writes', () => {
  it('builds the document page path from the contract', async () => {
    answer = async (url) =>
      url.startsWith('/api/v1/kb/documents?')
        ? json({ records: [], total: 0, size: 30, current: 2, pages: 0 })
        : json({});
    const page = await listKbDocuments(2, 30);
    expect(isFailure(page)).toBe(false);
    expect(calls.at(-1)?.url).toBe('/api/v1/kb/documents?current=2&size=30');
    expect(calls.at(-1)?.method).toBe('GET');
  });

  it('posts the ingest body and the search body unchanged', async () => {
    answer = async (url) => {
      if (url === '/api/v1/kb/documents') {
        return json({
          id: 'doc-1',
          title: 'Runbook',
          sourceType: 'TEXT',
          sourceRef: 'a.md',
          chunkCount: 3,
          createdBy: 'owner',
          createdAt: '2026-12-08T00:00:00Z',
          updatedAt: '2026-12-08T00:00:00Z',
        });
      }
      if (url === '/api/v1/kb/search') {
        return json({ mode: 'HYBRID', tookMillis: 12, hitCount: 0, hits: [] });
      }
      return json({});
    };

    const created = await ingestKbDocument({
      title: 'Runbook',
      sourceType: 'TEXT',
      sourceRef: 'a.md',
      content: 'body',
    });
    expect(isFailure(created)).toBe(false);
    expect(calls.at(-1)?.url).toBe('/api/v1/kb/documents');
    expect(calls.at(-1)?.method).toBe('POST');
    expect(JSON.parse(calls.at(-1)?.body ?? '{}')).toEqual({
      title: 'Runbook',
      sourceType: 'TEXT',
      sourceRef: 'a.md',
      content: 'body',
    });

    const hits = await searchKb('how to rotate', 'HYBRID', 8);
    expect(isFailure(hits)).toBe(false);
    expect(calls.at(-1)?.url).toBe('/api/v1/kb/search');
    expect(JSON.parse(calls.at(-1)?.body ?? '{}')).toEqual({
      query: 'how to rotate',
      mode: 'HYBRID',
      topK: 8,
    });
  });

  it('deletes a document with the right method and path', async () => {
    answer = async (url) =>
      url === '/api/v1/csrf'
        ? json({ token: 'csrf', headerName: 'X-CSRF' })
        : new Response(null, { status: 204 });
    expect(await deleteKbDocument('doc-1')).toBe(true);
    expect(calls.at(-1)?.url).toBe('/api/v1/kb/documents/doc-1');
    expect(calls.at(-1)?.method).toBe('DELETE');
  });

  it('classifies a refusal instead of returning it as a document', async () => {
    answer = async (url) =>
      url === '/api/v1/csrf'
        ? json({ token: 'csrf', headerName: 'X-CSRF' })
        : json({ error: 'not allowed', code: 'FORBIDDEN' }, 403);
    const failure = await ingestKbDocument({
      title: 'x',
      sourceType: 'TEXT',
      sourceRef: 'a',
      content: 'b',
    });
    expect(isFailure(failure)).toBe(true);
    if (isFailure(failure)) {
      expect(failure.kind).toBe('forbidden');
    }
  });

  it('passes the dataset id through the document page query', async () => {
    answer = async (url) =>
      url.startsWith('/api/v1/kb/documents?')
        ? json({ records: [], total: 0, size: 30, current: 2, pages: 0 })
        : json({});
    const page = await listKbDocuments(2, 30, 'ds-1');
    expect(isFailure(page)).toBe(false);
    expect(calls.at(-1)?.url).toBe('/api/v1/kb/documents?current=2&size=30&datasetId=ds-1');
    expect(calls.at(-1)?.method).toBe('GET');
  });

  it('carries the dataset id in the ingest body', async () => {
    const created = await ingestKbDocument({
      title: 'Runbook',
      sourceType: 'TEXT',
      sourceRef: 'a.md',
      content: 'body',
      datasetId: 'ds-9',
    });
    expect(isFailure(created)).toBe(false);
    expect(JSON.parse(calls.at(-1)?.body ?? '{}')).toEqual({
      title: 'Runbook',
      sourceType: 'TEXT',
      sourceRef: 'a.md',
      content: 'body',
      datasetId: 'ds-9',
    });
  });

  it('carries the dataset id in the search body', async () => {
    const hits = await searchKb('how to rotate', 'HYBRID', 8, 'ds-9');
    expect(isFailure(hits)).toBe(false);
    expect(calls.at(-1)?.url).toBe('/api/v1/kb/search');
    expect(JSON.parse(calls.at(-1)?.body ?? '{}')).toEqual({
      query: 'how to rotate',
      mode: 'HYBRID',
      topK: 8,
      datasetId: 'ds-9',
    });
  });
});

describe('knowledge-base datasets and chunks', () => {
  it('lists datasets with an optional status filter', async () => {
    answer = async (url) =>
      url.startsWith('/api/v1/kb/datasets')
        ? json([
            {
              id: 'ds-1',
              name: 'Ops',
              description: null,
              topK: 8,
              scoreThreshold: 0.2,
              status: 'ACTIVE',
              createdBy: 'owner',
              createdAt: '2026-12-08T00:00:00Z',
              updatedAt: '2026-12-08T00:00:00Z',
            },
          ])
        : json({});
    const datasets = await listKbDatasets('ACTIVE');
    expect(isFailure(datasets)).toBe(false);
    if (isFailure(datasets)) throw new Error('expected datasets');
    expect(datasets).toHaveLength(1);
    expect(calls.at(-1)?.url).toBe('/api/v1/kb/datasets?status=ACTIVE');
    expect(calls.at(-1)?.method).toBe('GET');
  });

  it('creates a dataset with a POST to the collection', async () => {
    const created = await createKbDataset({
      name: 'Ops',
      description: null,
      topK: 8,
      scoreThreshold: 0.2,
    });
    expect(isFailure(created)).toBe(false);
    expect(calls.at(-1)?.url).toBe('/api/v1/kb/datasets');
    expect(calls.at(-1)?.method).toBe('POST');
    expect(JSON.parse(calls.at(-1)?.body ?? '{}')).toEqual({
      name: 'Ops',
      description: null,
      topK: 8,
      scoreThreshold: 0.2,
    });
  });

  it('updates a dataset with a PUT to its own path', async () => {
    const updated = await updateKbDataset('ds-1', { name: 'Ops 2', topK: 5 });
    expect(isFailure(updated)).toBe(false);
    expect(calls.at(-1)?.url).toBe('/api/v1/kb/datasets/ds-1');
    expect(calls.at(-1)?.method).toBe('PUT');
    expect(JSON.parse(calls.at(-1)?.body ?? '{}')).toEqual({ name: 'Ops 2', topK: 5 });
  });

  it('archives a dataset with a DELETE and answers true', async () => {
    answer = async (url) =>
      url === '/api/v1/csrf'
        ? json({ token: 'csrf', headerName: 'X-CSRF' })
        : new Response(null, { status: 204 });
    expect(await archiveKbDataset('ds-1')).toBe(true);
    expect(calls.at(-1)?.url).toBe('/api/v1/kb/datasets/ds-1');
    expect(calls.at(-1)?.method).toBe('DELETE');
  });

  it("reads a document's chunks from its nested path", async () => {
    answer = async (url) =>
      url === '/api/v1/kb/documents/doc-1/chunks'
        ? json([{ id: 'c1', ordinal: 1, heading: null, content: 'x', tokenCount: 2 }])
        : json({});
    const chunks = await listKbChunks('doc-1');
    expect(isFailure(chunks)).toBe(false);
    if (isFailure(chunks)) throw new Error('expected chunks');
    expect(chunks).toHaveLength(1);
    expect(calls.at(-1)?.url).toBe('/api/v1/kb/documents/doc-1/chunks');
    expect(calls.at(-1)?.method).toBe('GET');
  });

  it('classifies a refusal for every dataset write and the chunk read', async () => {
    answer = async (url) =>
      url === '/api/v1/csrf'
        ? json({ token: 'csrf', headerName: 'X-CSRF' })
        : json({ error: 'not allowed', code: 'FORBIDDEN' }, 403);
    const failures = [
      await listKbDatasets(),
      await createKbDataset({ name: 'x' }),
      await updateKbDataset('ds-1', { name: 'x' }),
      await archiveKbDataset('ds-1'),
      await listKbChunks('doc-1'),
    ];
    expect(failures).toHaveLength(5);
    for (const failure of failures) {
      expect(isFailure(failure)).toBe(true);
      if (isFailure(failure)) {
        expect(failure.kind).toBe('forbidden');
      }
    }
  });
});
