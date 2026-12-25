// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, type Mock, vi } from 'vitest';
import type { Failure, Page, TransferRow } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { LIVE_POLL_MILLIS } from '../../hooks/useLiveRefresh';
import { GrantAll } from '../../test/permissions';
import { TransfersPanel } from './TransfersPanel';

const AGENT_ID = 'agent-1';

const ROW: TransferRow = {
  transferId: 't-1',
  direction: 'PUSH',
  state: 'IN_FLIGHT',
  pathDigest: 'digest-1',
  sizeBytes: 100,
  bytesTransferred: 40,
  sha256: 'ab'.repeat(32),
  openedAtEpochMillis: Date.parse('2026-11-18T00:00:00Z'),
  updatedAtEpochMillis: Date.parse('2026-11-18T00:01:00Z'),
  progressAtEpochMillis: Date.parse('2026-11-18T00:01:00Z'),
  detail: 'streaming',
};

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json', 'X-LightningPom-Truncated': 'false' },
  });
}

const calls: { url: string; method: string; body: unknown }[] = [];
let listRecords: TransferRow[];

const write = vi.fn();
const report: Reporter = () => write;

beforeEach(() => {
  listRecords = [ROW];
  calls.length = 0;
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: string | URL | Request, init?: RequestInit) => {
      const url = String(input);
      const method = init?.method ?? 'GET';
      calls.push({ url, method, body: init?.body });
      if (url === '/api/v1/csrf') {
        return json({ token: 't1', headerName: 'X-CSRF' });
      }
      // The cancel is a DELETE against the same collection the ledger reads, so it has to be matched first.
      if (method === 'DELETE' && url.startsWith(`/api/v1/agents/${AGENT_ID}/transfers/`)) {
        return json({ transferId: 't-1', outcome: 'CANCELLED', detail: '已登记取消' });
      }
      if (url.startsWith(`/api/v1/agents/${AGENT_ID}/transfers`)) {
        const current = /[?&]current=(\d+)/.exec(url)?.[1] ?? '1';
        const page: Page<TransferRow> = {
          records: listRecords,
          total: 25,
          size: 10,
          current: Number(current),
          pages: 3,
        };
        return json(page);
      }
      // The push and the pull are mocked at the same boundary even though the cases below drive the ledger.
      if (method === 'POST' && url.startsWith(`/api/v1/agents/${AGENT_ID}/files?`)) {
        return json({ transferId: 't-2', sizeBytes: 1, sha256: 'cd'.repeat(32) });
      }
      if (url.startsWith(`/api/v1/agents/${AGENT_ID}/files/content?`)) {
        return new Response(new Blob(['hello']), {
          status: 200,
          headers: { 'Content-Disposition': 'attachment; filename="a.txt"' },
        });
      }
      return json({ error: 'not found', code: 'NOT_FOUND' }, 404);
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  vi.useRealTimers();
  Reflect.deleteProperty(document, 'visibilityState');
});

function renderPanel() {
  return render(
    <GrantAll>
      <FailureReporterProvider report={report}>
        <TransfersPanel agentId={AGENT_ID} />
      </FailureReporterProvider>
    </GrantAll>,
  );
}

describe('the machine transfer ledger', () => {
  it('renders the ledger rows and reads the first page', async () => {
    renderPanel();

    // The state column reads through EnumTag (`enum.transferState.*`), not the raw backend key.
    expect(await screen.findByText('传输中')).not.toBeNull();
    expect(screen.getByText('推出去')).not.toBeNull();
    expect(screen.getByText('40 / 100')).not.toBeNull();
    // Page 1 at the default size is the bare collection, with no query string.
    expect(calls.some((call) => call.url === `/api/v1/agents/${AGENT_ID}/transfers`)).toBe(true);
  });

  it('asks for page 2 when the pager moves, because the page is part of the refresh subject', async () => {
    renderPanel();
    await screen.findByText('传输中');

    // The ledger polls while a transfer is in flight; a synchronous click keeps the poll from racing the
    // pager's state update.
    const pager = document.querySelector('.ant-pagination');
    if (pager === null) {
      throw new Error('the ledger pager did not render');
    }
    await act(async () => {
      fireEvent.click(within(pager as HTMLElement).getByText('2'));
      await Promise.resolve();
    });

    await waitFor(() =>
      expect(
        calls.some(
          (call) =>
            call.url.startsWith(`/api/v1/agents/${AGENT_ID}/transfers?`) &&
            call.url.includes('current=2'),
        ),
      ).toBe(true),
    );
  });

  it('polls only while a transfer is in flight', async () => {
    vi.useFakeTimers();
    Object.defineProperty(document, 'visibilityState', {
      configurable: true,
      get: () => 'visible',
    });
    renderPanel();
    await act(async () => {
      // The read chain is several awaits deep; flush the microtask queue rather than relying on a timer.
      for (let i = 0; i < 20; i += 1) {
        await Promise.resolve();
      }
    });

    const reads = () =>
      calls.filter((call) => call.url.startsWith(`/api/v1/agents/${AGENT_ID}/transfers`)).length;
    expect(reads()).toBe(1);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(LIVE_POLL_MILLIS);
    });
    expect(reads()).toBe(2);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(LIVE_POLL_MILLIS);
    });
    expect(reads()).toBe(3);
  });

  it('keeps a refused ledger read on the card and retries it there', async () => {
    let reads = 0;
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string | URL | Request) => {
        const url = String(input);
        if (url.startsWith(`/api/v1/agents/${AGENT_ID}/transfers`)) {
          reads += 1;
          return json({ error: 'principal may not READ_TRANSFERS', code: 'FORBIDDEN' }, 403);
        }
        return json({ error: 'not found', code: 'NOT_FOUND' }, 404);
      }),
    );
    const slots = new Map<string, Mock<(answer: Failure | null) => void>>();
    const ownReport: Reporter = (owner) => {
      let slot = slots.get(owner);
      if (slot === undefined) {
        slot = vi.fn<(answer: Failure | null) => void>();
        slots.set(owner, slot);
      }
      return slot;
    };

    render(
      <GrantAll>
        <FailureReporterProvider report={ownReport}>
          <TransfersPanel agentId={AGENT_ID} />
        </FailureReporterProvider>
      </GrantAll>,
    );

    await screen.findByText('权限不足');
    // The ledger does not read as an empty machine, and the shell slot is left with nothing to act on.
    expect(screen.queryByText('这台机器的台账里还没有传输')).toBeNull();
    expect(slots.get('transfers-ledger')?.mock.calls.at(-1)?.[0]).toBeNull();

    const before = reads;
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    await waitFor(() => expect(reads).toBeGreaterThan(before));
  });

  it('cancels through the confirm and sends the typed reason', async () => {
    renderPanel();
    await screen.findByText('传输中');

    fireEvent.change(screen.getByPlaceholderText('取消原因（可空，进审计链）'), {
      target: { value: 'stop' },
    });
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));
      await Promise.resolve();
    });

    // The confirm rides in the popconfirm overlay; find it globally rather than scoping to a class name.
    const confirm = await screen.findByRole('button', { name: /取消传\s*输/ });
    await act(async () => {
      fireEvent.click(confirm);
      await Promise.resolve();
    });

    await waitFor(() => {
      const cancel = calls.find(
        (call) =>
          call.method === 'DELETE' && call.url.startsWith(`/api/v1/agents/${AGENT_ID}/transfers/`),
      );
      expect(cancel?.url).toBe(`/api/v1/agents/${AGENT_ID}/transfers/t-1?reason=stop`);
    });
    expect(await screen.findByText('已告知对方停下')).not.toBeNull();
  });
});
