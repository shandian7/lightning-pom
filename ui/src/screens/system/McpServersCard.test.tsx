// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Failure, Page } from '../../api/api';
import type { McpServerView, McpToolView } from '../../api/mcpServers';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { McpServersCard } from './McpServersCard';

const SERVER: McpServerView = {
  id: 'server-1',
  name: 'Production ops',
  description: 'Read-only tools',
  transport: 'STREAMABLE',
  url: 'https://mcp.example.com/mcp',
  enabled: true,
  requestTimeoutMillis: 30_000,
  hasHeaders: true,
  headerNames: ['Authorization'],
  createdBy: 'owner',
  createdAtEpochMillis: 1,
  updatedBy: 'owner',
  updatedAtEpochMillis: 2,
  totalToolCount: 1,
  approvedToolCount: 0,
  pendingToolCount: 1,
  missingToolCount: 0,
};

const TOOL: McpToolView = {
  id: 'tool-uuid-1',
  serverId: SERVER.id,
  toolName: 'list_incidents',
  description: 'Lists incidents',
  inputSchema: { type: 'object', properties: {} },
  definition: { name: 'list_incidents' },
  definitionJson: '{"name":"list_incidents"}',
  definitionSha256: 'b'.repeat(64),
  annotations: { readOnlyHint: true },
  present: true,
  reviewStatus: 'PENDING',
  riskClass: null,
  approvedDefinitionSha256: null,
  approvedBy: null,
  approvedAtEpochMillis: null,
  lastSeenAtEpochMillis: 3,
  createdAtEpochMillis: 3,
  updatedAtEpochMillis: 3,
};

let serverPages: Page<McpServerView>;
let serverRequests: string[];
let writeCalls: { method: string; url: string; body: unknown }[];
let reviewAnswer: (body: unknown) => unknown;
let toolRisk: 'READ_ONLY' | 'WRITE' | null;

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

function page<T>(records: T[], total: number, current: number, size = 10): Page<T> {
  return { records, total, current, size, pages: Math.max(1, Math.ceil(total / size)) };
}

beforeEach(() => {
  serverPages = page([SERVER], 1, 1);
  serverRequests = [];
  writeCalls = [];
  reviewAnswer = (body) => ({ ...TOOL, ...(body as object), reviewStatus: 'APPROVED' });
  toolRisk = null;
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: string | URL, init?: RequestInit) => {
      const url = String(input);
      const method = init?.method ?? 'GET';
      if (url === '/api/v1/csrf') {
        return json({ token: 'csrf', headerName: 'X-CSRF' });
      }
      if (url.startsWith('/api/v1/mcp-servers/') && url.includes('/tools?') && method === 'GET') {
        return json(page([{ ...TOOL, riskClass: toolRisk }], 1, 1));
      }
      if (url.includes('/review')) {
        const body = JSON.parse(String(init?.body ?? '{}')) as unknown;
        writeCalls.push({ method, url, body });
        return json(reviewAnswer(body));
      }
      if (url === '/api/v1/mcp-servers' || url.startsWith('/api/v1/mcp-servers?')) {
        if (method === 'GET') {
          serverRequests.push(url);
          const requested = Number(
            new URL(url, 'https://console.test').searchParams.get('current') ?? '1',
          );
          return json({ ...serverPages, current: requested });
        }
        writeCalls.push({ method, url, body: init?.body });
        return json(SERVER);
      }
      if (url === `/api/v1/mcp-servers/${SERVER.id}` && method === 'PUT') {
        writeCalls.push({ method, url, body: init?.body });
        return json(SERVER);
      }
      if (url === `/api/v1/mcp-servers/${SERVER.id}` && method === 'DELETE') {
        writeCalls.push({ method, url, body: init?.body });
        serverPages = page([{ ...SERVER, id: 'other', name: 'Other' }], 10, 1);
        return new Response(null, { status: 204 });
      }
      return json({});
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const report: Reporter = () => (_failure: Failure | null) => {};

function renderCard() {
  return render(
    <FailureReporterProvider report={report}>
      <McpServersCard />
    </FailureReporterProvider>,
  );
}

async function openTools(user: ReturnType<typeof userEvent.setup>) {
  await user.click(await screen.findByRole('button', { name: '审核工具' }));
  await screen.findByText(TOOL.toolName);
}

describe('MCP server list paging', () => {
  it('uses ten rows by default and keeps the current page after a refresh', async () => {
    const user = userEvent.setup();
    serverPages = page(
      Array.from({ length: 10 }, (_, index) => ({
        ...SERVER,
        id: `s-${index}`,
        name: `Server ${index}`,
      })),
      21,
      1,
    );
    renderCard();
    expect(await screen.findByText('Server 0')).toBeTruthy();
    expect(serverRequests[0]).toBe('/api/v1/mcp-servers?current=1&size=10');

    const second = document.querySelector('.ant-pagination-item-2 a');
    if (second === null) throw new Error('page 2 control is missing');
    await user.click(second);
    await waitFor(() => expect(serverRequests.at(-1)).toContain('current=2'));

    await user.click(screen.getByRole('button', { name: '刷新' }));
    await waitFor(() => {
      const reads = serverRequests.filter((url) => url.includes('current=2'));
      expect(reads.length).toBeGreaterThanOrEqual(2);
    });
  });

  it('clamps a page that becomes empty after deletion', async () => {
    const user = userEvent.setup();
    serverPages = page([SERVER], 11, 2);
    renderCard();
    expect(await screen.findByText(SERVER.name)).toBeTruthy();
    fireEvent.click(document.querySelector('.ant-pagination-item-2 a') as Element);
    await waitFor(() => expect(serverRequests.at(-1)).toContain('current=2'));

    await user.click(screen.getByRole('button', { name: '删除' }));
    const confirmation = await waitFor(() => {
      const pop = document.querySelector('.ant-popconfirm');
      expect(pop).not.toBeNull();
      return pop as HTMLElement;
    });
    await user.click(within(confirmation).getByRole('button', { name: /删\s*除/ }));

    await waitFor(() => expect(serverRequests.at(-1)).toContain('current=1'));
  });
});

describe('MCP server editor secrets', () => {
  it('never fills saved headers back and omits a blank header value on update', async () => {
    const user = userEvent.setup();
    renderCard();
    await screen.findByText(SERVER.name);
    await user.click(screen.getByRole('button', { name: '编辑' }));

    const headers = await screen.findByLabelText('Header JSON（敏感）');
    expect((headers as HTMLTextAreaElement).value).toBe('');
    expect(document.body.textContent).not.toContain('Bearer super-secret');
    await user.click(screen.getByRole('button', { name: /保\s*存/ }));

    await waitFor(() => {
      const put = writeCalls.find((call) => call.method === 'PUT');
      expect(put).toBeDefined();
      const body = JSON.parse(String(put?.body)) as Record<string, unknown>;
      expect(body).not.toHaveProperty('headers');
      expect(body.name).toBe(SERVER.name);
    });
  });

  it('sends {} to clear headers and null as an explicit preserve', async () => {
    const user = userEvent.setup();
    renderCard();
    await screen.findByText(SERVER.name);
    await user.click(screen.getByRole('button', { name: '编辑' }));
    const headers = await screen.findByLabelText('Header JSON（敏感）');
    await user.type(headers, '{{}');
    await user.click(screen.getByRole('button', { name: /保\s*存/ }));
    await waitFor(() => expect(writeCalls.some((call) => call.method === 'PUT')).toBe(true));
    expect(
      JSON.parse(String(writeCalls.find((call) => call.method === 'PUT')?.body)),
    ).toMatchObject({
      headers: {},
    });

    await user.click(screen.getByRole('button', { name: '编辑' }));
    const again = await screen.findByLabelText('Header JSON（敏感）');
    expect((again as HTMLTextAreaElement).value).toBe('');
    await user.type(again, 'null');
    await user.click(screen.getByRole('button', { name: /保\s*存/ }));
    await waitFor(() => expect(writeCalls.filter((call) => call.method === 'PUT').length).toBe(2));
    const puts = writeCalls.filter((call) => call.method === 'PUT');
    expect(JSON.parse(String(puts[1]?.body))).toMatchObject({ headers: null });
  });
});

describe('MCP tool review', () => {
  it('requires a second confirmation before approving READ_ONLY and posts the tool UUID', async () => {
    const user = userEvent.setup();
    renderCard();
    await openTools(user);
    await user.click(screen.getByRole('button', { name: '标记为已审核只读并允许' }));

    expect(writeCalls.filter((call) => call.url.includes('/review'))).toHaveLength(0);
    const confirmation = await waitFor(() => {
      const pop = document.querySelector('.ant-popconfirm');
      expect(pop).not.toBeNull();
      return pop as HTMLElement;
    });
    expect(within(confirmation).getByText(/系统无法验证远程工具的真实行为/)).toBeTruthy();
    await user.click(within(confirmation).getByRole('button', { name: /确认审核并允许/ }));

    await waitFor(() => {
      const review = writeCalls.find((call) => call.url.includes('/review'));
      expect(review?.url).toBe(`/api/v1/mcp-servers/${SERVER.id}/tools/${TOOL.id}/review`);
      expect(review?.body).toEqual({ decision: 'APPROVED', riskClass: 'READ_ONLY' });
    });
  });

  it('disables approval for WRITE and explains that P0 does not execute it', async () => {
    const user = userEvent.setup();
    toolRisk = 'WRITE';
    renderCard();
    await screen.findByText(SERVER.name);
    await user.click(screen.getByRole('button', { name: '审核工具' }));
    expect(await screen.findByText(/P0 不支持写工具/)).toBeTruthy();
    const approve = screen.getByRole('button', { name: '标记为已审核只读并允许' });
    expect((approve as HTMLButtonElement).disabled).toBe(true);
  });
});
