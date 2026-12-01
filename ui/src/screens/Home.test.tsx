import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Failure } from '../api/api';
import {
  listAgentLabels,
  listAgents,
  listAlertDeliveries,
  listAlertRules,
  readAuditHealth,
  readAuditTail,
  readOpsSummary,
  readUsage,
} from '../api/api';
import { HomeScreen } from './Home';

vi.mock('../api/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/api')>();
  return {
    ...actual,
    listAgentLabels: vi.fn(),
    listAgents: vi.fn(),
    listAlertDeliveries: vi.fn(),
    listAlertRules: vi.fn(),
    readAuditHealth: vi.fn(),
    readAuditTail: vi.fn(),
    readOpsSummary: vi.fn(),
    readUsage: vi.fn(),
  };
});

function pageOf<T>(records: T[]) {
  return { records, total: records.length, size: records.length, current: 1, pages: 1 };
}

const SUMMARY = {
  staleMinutes: 15,
  members: 0,
  activeOwners: 0,
  cannotSignIn: 0,
  owingPasswordChange: 0,
  agents: 0,
  revokedAgents: 0,
  staleAgents: 0,
  inFlightTransfers: 0,
  cancelRequestedTransfers: 0,
  stalledInFlightTransfers: 0,
  expiredAbortInstructions: 0,
  auditGaps: 0,
  complete: true,
  judged: true,
  flags: [],
};

const USAGE = {
  current: { agents: 0, scripts: 0, builds: 0, transfers: 0, alerts: 0 },
  timeline: [],
};

beforeEach(() => {
  vi.useFakeTimers();
  window.history.replaceState(null, '', '#/home/30');
  vi.mocked(readOpsSummary).mockResolvedValue(SUMMARY);
  vi.mocked(readUsage).mockResolvedValue(USAGE);
  vi.mocked(listAgents).mockResolvedValue(pageOf([]));
  vi.mocked(listAgentLabels).mockResolvedValue([]);
  vi.mocked(listAlertRules).mockResolvedValue(pageOf([]));
  vi.mocked(listAlertDeliveries).mockResolvedValue(pageOf([]));
  vi.mocked(readAuditTail).mockResolvedValue({
    entries: [],
    intact: true,
    brokenAtSeq: null,
    hasOlder: false,
  });
  vi.mocked(readAuditHealth).mockResolvedValue({
    events: 0,
    intact: true,
    brokenAtSeq: null,
    complete: true,
  });
});

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.clearAllMocks();
  window.history.replaceState(null, '', '#');
});

async function flush() {
  await act(async () => {
    await Promise.resolve();
  });
}

function renderHome() {
  return render(<HomeScreen report={() => () => {}} />);
}

describe('home refresh scope', () => {
  it('reloads an idle page when the time window changes', async () => {
    renderHome();
    await flush();
    expect(readUsage).toHaveBeenCalledWith(30);

    await act(async () => {
      window.history.replaceState(null, '', '#/home/7');
      window.dispatchEvent(new HashChangeEvent('hashchange'));
      await Promise.resolve();
    });

    expect(readUsage).toHaveBeenCalledTimes(2);
    expect(readUsage).toHaveBeenLastCalledWith(7);
  });

  it('keeps a failed read on the page and retries it there', async () => {
    vi.useRealTimers();
    const failure: Failure = {
      kind: 'forbidden',
      code: 'FORBIDDEN',
      message: { text: 'principal may not READ_OPS' },
      detail: { key: 'failure.forbidden' },
    };
    vi.mocked(readOpsSummary).mockResolvedValueOnce(failure);
    renderHome();

    expect(await screen.findByText('这个账号在当前租户里做不了这件事')).toBeTruthy();
    expect(screen.getByRole('button', { name: /重\s*试/ })).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    await waitFor(() => expect(readOpsSummary).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(screen.queryByText('这个账号在当前租户里做不了这件事')).toBeNull());
  });

  it('polls only the live summary and deliveries while work is in flight', async () => {
    vi.mocked(readOpsSummary).mockResolvedValue({ ...SUMMARY, inFlightTransfers: 1 });
    renderHome();
    await flush();

    expect(readOpsSummary).toHaveBeenCalledTimes(1);
    expect(listAlertDeliveries).toHaveBeenCalledTimes(1);
    expect(listAgents).toHaveBeenCalledTimes(1);
    expect(listAlertRules).toHaveBeenCalledTimes(1);
    expect(readUsage).toHaveBeenCalledTimes(1);

    await act(async () => {
      vi.advanceTimersByTime(5_000);
      await Promise.resolve();
    });

    expect(readOpsSummary).toHaveBeenCalledTimes(2);
    expect(listAlertDeliveries).toHaveBeenCalledTimes(2);
    expect(listAgents).toHaveBeenCalledTimes(1);
    expect(listAlertRules).toHaveBeenCalledTimes(1);
    expect(readUsage).toHaveBeenCalledTimes(1);

    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: /刷新/ }));
      await Promise.resolve();
    });

    expect(readOpsSummary).toHaveBeenCalledTimes(3);
    expect(listAlertDeliveries).toHaveBeenCalledTimes(3);
    expect(listAgents).toHaveBeenCalledTimes(2);
    expect(listAlertRules).toHaveBeenCalledTimes(2);
    expect(readUsage).toHaveBeenCalledTimes(2);
  });
});
