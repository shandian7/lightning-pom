// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { GrantAll } from '../../test/permissions';
import { PipelineChainEvents } from './PipelineChainEvents';
import { PipelineChains } from './PipelineChains';

const report: Reporter = () => vi.fn();
const calls: { url: string; method: string; body: string | null }[] = [];
let answer: (url: string, init?: RequestInit) => Promise<Response>;

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

function page(records: unknown[], current = 1, size = 10) {
  return { records, total: records.length, current, size, pages: records.length ? 1 : 0 };
}

beforeEach(() => {
  calls.length = 0;
  answer = async (url) => {
    if (url === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
    if (url.startsWith('/api/v1/pipelines?'))
      return json(
        page([
          { id: 'pipe-1', name: 'upstream' },
          { id: 'pipe-2', name: 'downstream' },
        ]),
      );
    if (url.includes('/chains?')) return json(page([]));
    return json({});
  };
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

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  document.querySelectorAll('.ant-modal-root, .ant-select-dropdown').forEach((element) => {
    element.remove();
  });
});

async function pick(select: HTMLElement, label: string) {
  fireEvent.mouseDown(select.closest('.ant-select-selector') ?? select);
  await waitFor(() => {
    const dropdown = [
      ...document.querySelectorAll<HTMLElement>(
        '.ant-select-dropdown:not(.ant-select-dropdown-hidden)',
      ),
    ]
      .flatMap((element) => [...element.querySelectorAll<HTMLElement>('.ant-select-item-option')])
      .find((option) => option.textContent === label);
    expect(dropdown).toBeTruthy();
    fireEvent.click(dropdown as HTMLElement);
  });
}

describe('pipeline chain screens', () => {
  it('creates a same-tenant chain with a parameter mapping', async () => {
    let created: unknown = null;
    answer = async (url, init) => {
      if (url === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
      if (url.startsWith('/api/v1/pipelines?'))
        return json(
          page([
            { id: 'pipe-1', name: 'upstream' },
            { id: 'pipe-2', name: 'downstream' },
          ]),
        );
      if (url.includes('/chains?') && init?.method !== 'POST')
        return json(page(created ? [created] : []));
      if (url.endsWith('/chains') && init?.method === 'POST') {
        const body = JSON.parse(String(init.body)) as Record<string, unknown>;
        created = { id: 'chain-1', ...body };
        return json(
          { id: 'chain-1', ...body, createdAtEpochMillis: 1, updatedAtEpochMillis: 2 },
          201,
        );
      }
      return json({});
    };
    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <PipelineChains definitionId="pipe-1" />
        </FailureReporterProvider>
      </GrantAll>,
    );

    fireEvent.click(await screen.findByRole('button', { name: '新建链' }));
    await pick(screen.getByRole('combobox', { name: '下游流水线' }), 'downstream');
    fireEvent.change(screen.getByLabelText('参数映射（JSON）'), {
      target: { value: '{"env":"params.env"}' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'OK' }));

    await waitFor(() => {
      const post = calls.find((call) => call.method === 'POST' && call.url.endsWith('/chains'));
      expect(post?.body).toContain('"downstreamDefinitionId":"pipe-2"');
      expect(post?.body).toContain('"parameterMapping":{"env":"params.env"}');
      expect(screen.getAllByText('downstream').length).toBeGreaterThan(0);
    });
  });

  it('binds a cross-tenant grant and submits its id', async () => {
    let created: unknown = null;
    answer = async (url, init) => {
      if (url === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
      if (url.startsWith('/api/v1/pipelines?'))
        return json(
          page([
            { id: 'pipe-1', name: 'upstream' },
            { id: 'pipe-2', name: 'downstream' },
          ]),
        );
      if (url.startsWith('/api/v1/pipeline-grants?'))
        return json(
          page([
            {
              id: 'grant-1',
              tenantId: 'tenant-a',
              direction: 'OUTBOUND',
              counterpartyTenantId: 'tenant-b',
              upstreamDefinitionId: 'pipe-1',
              downstreamDefinitionId: 'pipe-3',
              scopes: ['TRIGGER'],
              enabled: true,
              approved: true,
              expiresAtEpochMillis: null,
              createdAtEpochMillis: 1,
              updatedAtEpochMillis: 1,
            },
          ]),
        );
      if (url.includes('/chains?') && init?.method !== 'POST')
        return json(page(created ? [created] : []));
      if (url.endsWith('/chains') && init?.method === 'POST') {
        const body = JSON.parse(String(init.body)) as Record<string, unknown>;
        created = { id: 'chain-1', ...body };
        return json(
          { id: 'chain-1', ...body, createdAtEpochMillis: 1, updatedAtEpochMillis: 2 },
          201,
        );
      }
      return json({});
    };
    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <PipelineChains definitionId="pipe-1" />
        </FailureReporterProvider>
      </GrantAll>,
    );

    fireEvent.click(await screen.findByRole('button', { name: /新建链/ }));
    await pick(screen.getByRole('combobox', { name: /跨租户授权/ }), 'tenant-b · pipe-3');
    fireEvent.click(screen.getByRole('button', { name: 'OK' }));

    await waitFor(() => {
      const post = calls.find((call) => call.method === 'POST' && call.url.endsWith('/chains'));
      expect(post?.body).toContain('"grantId":"grant-1"');
      expect(post?.body).toContain('"downstreamDefinitionId":"pipe-3"');
    });
  });

  it('shows chain event reasons and a downstream run link', async () => {
    answer = async (url) => {
      if (url.includes('/chain-events?'))
        return json(
          page([
            {
              id: 'event-1',
              chainTriggerId: 'chain-1',
              upstreamRunId: 'run-1',
              upstreamDefinitionId: 'pipe-1',
              downstreamDefinitionId: 'pipe-2',
              upstreamStatus: 'SUCCEEDED',
              onStatus: 'SUCCEEDED',
              state: 'SKIPPED',
              reason: 'CHAIN_STALE',
              downstreamRunId: null,
              attempts: 1,
              nextAttemptAtEpochMillis: null,
              createdAtEpochMillis: 1,
              updatedAtEpochMillis: 2,
            },
            {
              id: 'event-2',
              chainTriggerId: 'chain-2',
              upstreamRunId: 'run-1',
              upstreamDefinitionId: 'pipe-1',
              downstreamDefinitionId: 'pipe-2',
              upstreamStatus: 'SUCCEEDED',
              onStatus: 'SUCCEEDED',
              state: 'STARTED',
              reason: null,
              downstreamRunId: 'run-2',
              attempts: 1,
              nextAttemptAtEpochMillis: null,
              createdAtEpochMillis: 2,
              updatedAtEpochMillis: 3,
            },
          ]),
        );
      return json(page([]));
    };
    render(
      <FailureReporterProvider report={report}>
        <PipelineChainEvents runId="run-1" />
      </FailureReporterProvider>,
    );

    expect(await screen.findByText('CHAIN_STALE')).toBeTruthy();
    expect(screen.getByRole('link', { name: 'run-2' }).getAttribute('href')).toBe(
      '#/pipelines/runs/pipe-2/run-2',
    );
  });

  it('keeps a failed chain read in the panel and re-reads on retry', async () => {
    let fail = true;
    let chainReads = 0;
    answer = async (url) => {
      if (url === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
      if (url.startsWith('/api/v1/pipelines?'))
        return json(page([{ id: 'pipe-1', name: 'upstream' }]));
      if (url.startsWith('/api/v1/pipeline-grants?')) return json(page([]));
      if (url.includes('/chains?')) {
        chainReads += 1;
        if (fail) {
          fail = false;
          return json({ error: 'control plane down', code: 'INTERNAL_ERROR' }, 500);
        }
        return json(page([]));
      }
      return json({});
    };
    render(
      <FailureReporterProvider report={report}>
        <PipelineChains definitionId="pipe-1" />
      </FailureReporterProvider>,
    );

    expect(await screen.findByText('control plane down')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    await waitFor(() => expect(screen.queryByText('control plane down')).toBeNull());
    expect(chainReads).toBe(2);
  });

  it('keeps a failed chain-event read beside the table and retries it', async () => {
    let fail = true;
    let reads = 0;
    answer = async (url) => {
      if (url === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
      if (url.includes('/chain-events?')) {
        reads += 1;
        if (fail) {
          fail = false;
          return json({ error: 'control plane down', code: 'INTERNAL_ERROR' }, 500);
        }
        return json(page([]));
      }
      return json(page([]));
    };
    render(
      <FailureReporterProvider report={report}>
        <PipelineChainEvents runId="run-1" />
      </FailureReporterProvider>,
    );

    expect(await screen.findByText('control plane down')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    await waitFor(() => expect(screen.queryByText('control plane down')).toBeNull());
    expect(reads).toBe(2);
  });
});
