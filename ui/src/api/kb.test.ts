import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { deleteKbDocument, ingestKbDocument, listKbDocuments, searchKb } from './kb';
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
});
