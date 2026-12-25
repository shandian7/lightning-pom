// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { BatchDrawer, buildBatchDispatch } from './BatchDrawer';
import type { Agent, CommandBatchTarget, CommandBatchView, PermissionView } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { PermissionProvider } from '../../permissions/PermissionProvider';

/**
 * The batch drawer's two promises: the dispatch carries exactly the selected machines' ids and the
 * operator's minutes as milliseconds, and a running batch can be cancelled without pretending the already
 * running commands were recalled.
 */

function answered(status: number, body: object): Response {
  return new Response(JSON.stringify(body), { status });
}

type Handler = (url: string, init?: RequestInit) => Promise<Response>;
let handler: Handler;

beforeEach(() => {
  handler = async () => answered(404, {});
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: RequestInit) => handler(url, init)),
  );
});

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.unstubAllGlobals();
  Reflect.deleteProperty(document, 'visibilityState');
});

const AGENTS: Agent[] = [
  {
    id: 'ag-1',
    name: 'edge-1',
    publicKeyFingerprint: 'SHA-256:abc',
    agentVersion: '1.0.0',
    enrolledAtEpochMillis: Date.parse('2026-11-11T08:00:00Z'),
    lastSeenAtEpochMillis: Date.parse('2026-11-11T09:00:00Z'),
    revokedAtEpochMillis: null,
    versionMatches: true,
  },
  {
    id: 'ag-2',
    name: 'edge-2',
    publicKeyFingerprint: 'SHA-256:def',
    agentVersion: '1.0.0',
    enrolledAtEpochMillis: Date.parse('2026-11-11T08:00:00Z'),
    lastSeenAtEpochMillis: Date.parse('2026-11-11T09:00:00Z'),
    revokedAtEpochMillis: null,
    versionMatches: true,
  },
];

const TARGETS: CommandBatchTarget[] = [
  { agentId: 'ag-1', runId: 'run-1', state: 'SUCCEEDED', error: null },
  { agentId: 'ag-2', runId: null, state: 'CANCELLED', error: null },
];

const BATCH: CommandBatchView = {
  id: 'batch-1',
  scriptId: 'script-1',
  requestedBy: 'admin',
  status: 'CANCELLED',
  targetCount: 2,
  concurrency: 1,
  timeoutMillis: 300_000,
  cancelRequested: true,
  createdAtEpochMillis: Date.parse('2026-11-17T02:00:00Z'),
  variableCount: 0,
  secretCount: 0,
  targets: TARGETS,
};

const RUNNING: CommandBatchView = {
  ...BATCH,
  status: 'RUNNING',
  cancelRequested: false,
  targets: [
    { agentId: 'ag-1', runId: 'run-1', state: 'RUNNING', error: null },
    { agentId: 'ag-2', runId: null, state: 'QUEUED', error: null },
  ],
};

function reporter(): Reporter {
  return () => vi.fn();
}

const PERMISSIONS: PermissionView = {
  userId: 'admin',
  tenantId: 't-1',
  platformAdmin: false,
  roles: [],
  actions: ['DISPATCH_COMMAND'],
  menus: ['agents'],
  buttons: ['agents.dispatch'],
  scopes: {},
};

function renderDrawer() {
  return render(
    <PermissionProvider tenant="t-1" loader={async () => PERMISSIONS}>
      <FailureReporterProvider report={reporter()}>
        <BatchDrawer open agents={AGENTS} onClose={() => {}} />
      </FailureReporterProvider>
    </PermissionProvider>,
  );
}

describe('the batch dispatch request', () => {
  it('carries the selected machines as ids and minutes as milliseconds', () => {
    expect(
      buildBatchDispatch(AGENTS, { scriptId: 's-1', concurrency: 3, timeoutMinutes: 5 }),
    ).toEqual({
      scriptId: 's-1',
      agentIds: ['ag-1', 'ag-2'],
      concurrency: 3,
      timeoutMillis: 300_000,
    });
  });

  it('maps variables and secret references, dropping unnamed rows', () => {
    expect(
      buildBatchDispatch(AGENTS, {
        scriptId: 's-1',
        concurrency: 1,
        timeoutMinutes: 1,
        variables: [
          { name: 'TARGET', value: 'edge' },
          { name: '', value: 'ignored' },
        ],
        secrets: [{ name: 'TOKEN', assetId: 'asset-1' }],
      }),
    ).toEqual({
      scriptId: 's-1',
      agentIds: ['ag-1', 'ag-2'],
      concurrency: 1,
      timeoutMillis: 60_000,
      variables: { TARGET: 'edge' },
      secretRefs: { TOKEN: 'asset-1' },
    });
  });

  it('does not send a machine name where an id belongs', () => {
    const request = buildBatchDispatch(AGENTS, {
      scriptId: 's-1',
      concurrency: 1,
      timeoutMinutes: 1,
    });
    expect(request.agentIds).not.toContain('edge-1');
    expect(request.timeoutMillis).toBe(60_000);
  });
});

describe('the batch drawer', () => {
  it('opens a batch from the history and refuses a second cancel once one is requested', async () => {
    handler = async (url, init) => {
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/command-batches' && init?.method === undefined) {
        return answered(200, { records: [BATCH], total: 1, size: 20, current: 1, pages: 1 });
      }
      if (url === '/api/v1/command-batches/batch-1' && init?.method === undefined) {
        return answered(200, BATCH);
      }
      return answered(404, {});
    };
    renderDrawer();

    await screen.findByText(/batch-1/);
    const user = userEvent.setup();
    await user.click(screen.getByRole('button', { name: /查\s*看/ }));
    await screen.findByText('已请求取消');
    expect(screen.queryByRole('button', { name: /取消/ })).toBeNull();
  });

  it('stops polling while closed and pauses while the tab is hidden', async () => {
    vi.useFakeTimers();
    let visibility: DocumentVisibilityState = 'visible';
    Object.defineProperty(document, 'visibilityState', {
      configurable: true,
      get: () => visibility,
    });
    let detailReads = 0;
    handler = async (url, init) => {
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/command-batches' && init?.method === undefined) {
        return answered(200, { records: [RUNNING], total: 1, size: 20, current: 1, pages: 1 });
      }
      if (url === '/api/v1/command-batches/batch-1' && init?.method === undefined) {
        detailReads += 1;
        return answered(200, RUNNING);
      }
      return answered(404, {});
    };
    const view = (open: boolean) => (
      <PermissionProvider tenant="t-1" loader={async () => PERMISSIONS}>
        <FailureReporterProvider report={reporter()}>
          <BatchDrawer open={open} agents={AGENTS} onClose={() => {}} />
        </FailureReporterProvider>
      </PermissionProvider>
    );
    const { rerender } = render(view(true));
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    fireEvent.click(screen.getByRole('button', { name: /查\s*看/ }));
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(detailReads).toBe(1);

    rerender(view(false));
    await act(async () => {
      await vi.advanceTimersByTimeAsync(5_000);
    });
    expect(detailReads).toBe(1);

    rerender(view(true));
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    fireEvent.click(screen.getByRole('button', { name: /查\s*看/ }));
    await act(async () => {
      await vi.advanceTimersByTimeAsync(0);
    });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(1_000);
    });
    expect(detailReads).toBe(3);

    visibility = 'hidden';
    await act(async () => {
      document.dispatchEvent(new Event('visibilitychange'));
      await vi.advanceTimersByTimeAsync(5_000);
    });
    expect(detailReads).toBe(3);

    visibility = 'visible';
    await act(async () => {
      document.dispatchEvent(new Event('visibilitychange'));
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(detailReads).toBe(4);
  });

  it('asks the backend to cancel a running batch that has no cancel requested yet', async () => {
    let cancelled = false;
    handler = async (url, init) => {
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/command-batches' && init?.method === undefined) {
        return answered(200, { records: [RUNNING], total: 1, size: 20, current: 1, pages: 1 });
      }
      if (url === '/api/v1/command-batches/batch-1' && init?.method === undefined) {
        return answered(200, RUNNING);
      }
      if (url === '/api/v1/command-batches/batch-1/cancel' && init?.method === 'POST') {
        cancelled = true;
        return answered(202, { ...RUNNING, cancelRequested: true });
      }
      return answered(404, {});
    };
    renderDrawer();

    await screen.findByText(/batch-1/);
    const user = userEvent.setup();
    await user.click(screen.getByRole('button', { name: /查\s*看/ }));
    await user.click(await screen.findByRole('button', { name: /取消/ }));
    // The cancel is a batch-wide interrupt, so it confirms first; the popconfirm repeats the same label.
    const confirmCancel = screen.getAllByRole('button', { name: '取消批次' }).at(-1);
    if (confirmCancel === undefined) {
      throw new Error('the cancel confirm did not open');
    }
    await user.click(confirmCancel);

    expect(cancelled).toBe(true);
    expect(await screen.findByText('已请求取消')).toBeTruthy();
  });
});
