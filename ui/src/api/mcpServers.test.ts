// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { isFailure } from './core';
import {
  createMcpServer,
  listMcpServerTools,
  listMcpServers,
  listSelectableMcpServers,
  reviewMcpTool,
  updateMcpServer,
  type McpServerBody,
} from './mcpServers';

const calls: { url: string; method: string; body: string | null }[] = [];
let answer: (url: string, method: string) => Promise<Response>;

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

const SERVER_BODY: McpServerBody = {
  name: 'Ops',
  description: null,
  url: 'https://mcp.example.com/mcp',
  enabled: true,
  requestTimeoutMillis: 30_000,
};

beforeEach(() => {
  calls.length = 0;
  answer = async () => json({});
  vi.stubGlobal(
    'fetch',
    vi.fn((input: string | URL, init?: RequestInit) => {
      const url = String(input);
      const method = init?.method ?? 'GET';
      calls.push({ url, method, body: init?.body ? String(init.body) : null });
      if (url === '/api/v1/csrf') {
        return Promise.resolve(json({ token: 'csrf', headerName: 'X-CSRF' }));
      }
      return answer(url, method);
    }),
  );
});

afterEach(() => vi.unstubAllGlobals());

describe('external MCP server API', () => {
  it('builds the paged management query and keeps false enabled filters', async () => {
    answer = async (url) =>
      url.startsWith('/api/v1/mcp-servers?')
        ? json({ records: [], total: 0, size: 10, current: 2, pages: 0 })
        : json({});
    const page = await listMcpServers(2, 10, { q: 'prod ops', enabled: false });
    expect(isFailure(page)).toBe(false);
    expect(calls.at(-1)?.url).toBe(
      '/api/v1/mcp-servers?current=2&size=10&q=prod+ops&enabled=false',
    );
    expect(calls.at(-1)?.method).toBe('GET');
  });

  it('creates and updates with the complete mutable body', async () => {
    answer = async () => json({ id: 'server-1' });
    await createMcpServer({ ...SERVER_BODY, headers: { Authorization: 'Bearer secret' } });
    expect(calls.at(-1)).toMatchObject({
      url: '/api/v1/mcp-servers',
      method: 'POST',
      body: JSON.stringify({ ...SERVER_BODY, headers: { Authorization: 'Bearer secret' } }),
    });

    await updateMcpServer('server/1', SERVER_BODY);
    expect(calls.at(-1)).toMatchObject({
      url: '/api/v1/mcp-servers/server%2F1',
      method: 'PUT',
      body: JSON.stringify(SERVER_BODY),
    });
  });

  it('uses the tool UUID in the review URL and sends decision plus risk', async () => {
    answer = async (url) =>
      url.includes('/review')
        ? json({ id: 'tool-1', reviewStatus: 'APPROVED', riskClass: 'READ_ONLY' })
        : json({ records: [], total: 0, size: 10, current: 1, pages: 0 });

    const tools = await listMcpServerTools('server-1', 1, 10, {
      reviewStatus: 'PENDING',
      present: true,
    });
    expect(isFailure(tools)).toBe(false);
    expect(calls.at(-1)?.url).toBe(
      '/api/v1/mcp-servers/server-1/tools?current=1&size=10&reviewStatus=PENDING&present=true',
    );

    const reviewed = await reviewMcpTool('server-1', 'tool-1', {
      decision: 'APPROVED',
      riskClass: 'READ_ONLY',
    });
    expect(isFailure(reviewed)).toBe(false);
    expect(calls.at(-1)).toMatchObject({
      url: '/api/v1/mcp-servers/server-1/tools/tool-1/review',
      method: 'POST',
      body: JSON.stringify({ decision: 'APPROVED', riskClass: 'READ_ONLY' }),
    });

    await reviewMcpTool('server-1', 'tool-1', { decision: 'BLOCKED', riskClass: null });
    expect(JSON.parse(calls.at(-1)?.body ?? '{}')).toEqual({
      decision: 'BLOCKED',
      riskClass: null,
    });
  });

  it('exposes the chat-only selectable projection without management fields', async () => {
    answer = async (url) =>
      url === '/api/v1/mcp-servers/selectable'
        ? json([
            {
              id: 'server-1',
              name: 'Ops',
              description: null,
              approvedToolCount: 2,
            },
          ])
        : json({});
    const servers = await listSelectableMcpServers();
    expect(isFailure(servers)).toBe(false);
    if (!isFailure(servers)) {
      expect(servers[0]).toEqual({
        id: 'server-1',
        name: 'Ops',
        description: null,
        approvedToolCount: 2,
      });
    }
    expect(calls.at(-1)?.method).toBe('GET');
  });

  it('classifies a refused review through the shared failure path', async () => {
    answer = async () => json({ error: 'not allowed', code: 'FORBIDDEN' }, 403);
    const result = await reviewMcpTool('server-1', 'tool-1', {
      decision: 'APPROVED',
      riskClass: 'READ_ONLY',
    });
    expect(isFailure(result)).toBe(true);
    if (isFailure(result)) expect(result.kind).toBe('forbidden');
  });
});
