// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { isFailure } from './core';
import { listMcpClients, registerMcpClient, revokeMcpClient, testMcpClient } from './mcp';

/**
 * The console's MCP client administration. A registration hands back the one token the operator will ever
 * see, so this suite pins the exact body (name, client id, role) and that the single-use token survives the
 * wrapper intact. The refusal cases matter as much: the token-minting door must never be confused with a
 * successful registration by an error message that looks like a client.
 */

const calls: { url: string; method: string; body: string | null }[] = [];
let answer: (url: string, init?: RequestInit) => Promise<Response>;

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

const CLIENT = {
  id: 'row-1',
  clientId: 'ci-1',
  name: 'ci',
  role: 'OBSERVER',
  tokenPrefix: 'mcp_abc',
  createdBy: 'owner',
  createdAt: '2026-12-08T00:00:00Z',
  revokedAt: null,
  lastUsedAt: null,
};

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

describe('MCP client administration', () => {
  it('builds the client page path from the contract', async () => {
    answer = async (url) =>
      url.startsWith('/api/v1/mcp-clients?')
        ? json({ records: [], total: 0, size: 30, current: 2, pages: 0 })
        : json({});
    const page = await listMcpClients(2, 30);
    expect(isFailure(page)).toBe(false);
    expect(calls.at(-1)?.url).toBe('/api/v1/mcp-clients?current=2&size=30');
    expect(calls.at(-1)?.method).toBe('GET');
  });

  it('posts name, client id and role, then keeps the one-time token', async () => {
    answer = async (url) =>
      url === '/api/v1/mcp-clients' ? json({ client: CLIENT, token: 'mcp_abcdefgh' }) : json({});
    const registration = await registerMcpClient('ci', 'ci-1', 'OBSERVER');
    expect(isFailure(registration)).toBe(false);
    expect(calls.at(-1)?.method).toBe('POST');
    expect(JSON.parse(calls.at(-1)?.body ?? '{}')).toEqual({
      name: 'ci',
      clientId: 'ci-1',
      role: 'OBSERVER',
    });
    if (!isFailure(registration)) {
      expect(registration.token).toBe('mcp_abcdefgh');
      expect(registration.client.role).toBe('OBSERVER');
    }
  });

  it('revokes with DELETE and tests with a bodyless POST', async () => {
    answer = async (url) => {
      if (url === '/api/v1/mcp-clients/row-1' && calls.at(-1)?.method === 'DELETE') {
        return json({ ...CLIENT, revokedAt: '2026-12-09T00:00:00Z' });
      }
      if (url === '/api/v1/mcp-clients/row-1/test') {
        return json({ ok: true, clientId: 'ci-1', role: 'OBSERVER', reason: 'OK' });
      }
      return json({});
    };

    const revoked = await revokeMcpClient('row-1');
    expect(isFailure(revoked)).toBe(false);
    expect(calls.at(-1)?.method).toBe('DELETE');

    const result = await testMcpClient('row-1');
    expect(isFailure(result)).toBe(false);
    expect(calls.at(-1)?.url).toBe('/api/v1/mcp-clients/row-1/test');
    expect(calls.at(-1)?.method).toBe('POST');
  });

  it('classifies a refused registration instead of returning a client', async () => {
    answer = async (url) =>
      url === '/api/v1/csrf'
        ? json({ token: 'csrf', headerName: 'X-CSRF' })
        : json({ error: 'role not grantable', code: 'FORBIDDEN' }, 403);
    const failure = await registerMcpClient('ci', 'ci-1', 'OWNER');
    expect(isFailure(failure)).toBe(true);
    if (isFailure(failure)) {
      expect(failure.kind).toBe('forbidden');
    }
  });
});
