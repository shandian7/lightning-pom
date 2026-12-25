// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Failure, OpsSummary } from '../api/api';
import {
  listAgentLabels,
  listAgents,
  listAlertDeliveries,
  listAlertRules,
  readAlertSummary,
  readAuditHealth,
  readAuditTail,
  readOpsSummary,
  readUsage,
} from '../api/api';
import { FailureReporterProvider } from '../components/FailureReporter';
import { HomeScreen } from './Home';

vi.mock('../api/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/api')>();
  return {
    ...actual,
    listAgentLabels: vi.fn(),
    listAgents: vi.fn(),
    listAlertDeliveries: vi.fn(),
    listAlertRules: vi.fn(),
    readAlertSummary: vi.fn(),
    readAuditHealth: vi.fn(),
    readAuditTail: vi.fn(),
    readOpsSummary: vi.fn(),
    readUsage: vi.fn(),
  };
});

const SUMMARY: OpsSummary = {
  staleMinutes: 15,
  members: 0,
  activeOwners: 0,
  cannotSignIn: 0,
  owingPasswordChange: 0,
  agents: 0,
  revokedAgents: 0,
  staleAgents: 0,
  neverSeenAgents: 0,
  heartbeatStaleAgents: 0,
  inFlightTransfers: 0,
  cancelRequestedTransfers: 0,
  stalledInFlightTransfers: 0,
  expiredAbortInstructions: 0,
  auditGaps: 0,
  complete: true,
  judged: true,
  flags: [],
};

const ALERT_SUMMARY = {
  rules: {
    total: 2,
    enabled: 2,
    bySeverity: { CRITICAL: 1, WARNING: 1, INFO: 0 },
  },
  deliveries: {
    total: 0,
    byStatus: { PENDING: 0, SENT: 0, DEAD: 0 },
  },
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
  vi.mocked(listAgentLabels).mockResolvedValue([]);
  vi.mocked(readAlertSummary).mockResolvedValue(ALERT_SUMMARY);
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
    anchorVerdict: 'UNCOMPARED',
    anchorAnchoredSeq: 0,
    anchorHeadSeq: 0,
    anchorObservedAtEpochMillis: null,
    anchorAgeMillis: null,
    anchorStale: false,
    anchorProblem: null,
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
  return render(
    <FailureReporterProvider report={() => () => {}}>
      <HomeScreen />
    </FailureReporterProvider>,
  );
}

describe('home first read', () => {
  it('reads the six aggregates and never the old 200-row lists', async () => {
    renderHome();
    await flush();

    expect(readOpsSummary).toHaveBeenCalledTimes(1);
    expect(readOpsSummary).toHaveBeenCalledWith(15);
    expect(readUsage).toHaveBeenCalledTimes(1);
    expect(readUsage).toHaveBeenCalledWith(30);
    expect(listAgentLabels).toHaveBeenCalledTimes(1);
    expect(readAlertSummary).toHaveBeenCalledTimes(1);
    expect(readAuditTail).toHaveBeenCalledTimes(1);
    expect(readAuditTail).toHaveBeenCalledWith(null, 12);
    expect(readAuditHealth).toHaveBeenCalledTimes(1);

    expect(listAgents).not.toHaveBeenCalled();
    expect(listAlertRules).not.toHaveBeenCalled();
    expect(listAlertDeliveries).not.toHaveBeenCalled();
    expect(screen.getByText(/系统运行正常/)).toBeTruthy();
  });
});

describe('home attention list', () => {
  it('orders errors before warnings before information and links every row to its owner', async () => {
    vi.mocked(readOpsSummary).mockResolvedValue({
      ...SUMMARY,
      auditGaps: 2,
      inFlightTransfers: 1,
      stalledInFlightTransfers: 1,
      heartbeatStaleAgents: 3,
      neverSeenAgents: 1,
    });
    vi.mocked(readAlertSummary).mockResolvedValue({
      rules: {
        total: 5,
        enabled: 0,
        bySeverity: { CRITICAL: 4, WARNING: 1, INFO: 0 },
      },
      deliveries: {
        total: 6,
        byStatus: { PENDING: 4, SENT: 0, DEAD: 2 },
      },
    });
    vi.mocked(readAuditHealth).mockResolvedValue({
      events: 10,
      intact: false,
      brokenAtSeq: 7,
      complete: true,
      anchorVerdict: 'CONTRADICTED',
      anchorAnchoredSeq: 3,
      anchorHeadSeq: 10,
      anchorObservedAtEpochMillis: 1,
      anchorAgeMillis: 2,
      anchorStale: false,
      anchorProblem: 'the tail was rewritten',
    });

    const { container } = renderHome();
    await flush();

    const rows = [...container.querySelectorAll<HTMLAnchorElement>('.lp-attention-item')];
    expect(rows.map((row) => row.getAttribute('href'))).toEqual([
      '#/audit/chain',
      '#/audit/ops',
      '#/alerts/deliveries/status/DEAD',
      '#/audit/ops',
      '#/agents/filter/stale',
      '#/agents/filter/never-seen',
      '#/alerts/deliveries/status/PENDING',
      '#/alerts/rules',
    ]);
    expect(rows.map((row) => row.querySelector('.lp-attention-count')?.textContent)).toEqual([
      '1',
      '2',
      '2',
      '1',
      '3',
      '1',
      '4',
      '0',
    ]);
    expect(rows.map((row) => row.className)).toEqual([
      'lp-attention-item lp-attention-item--error',
      'lp-attention-item lp-attention-item--error',
      'lp-attention-item lp-attention-item--error',
      'lp-attention-item lp-attention-item--warning',
      'lp-attention-item lp-attention-item--warning',
      'lp-attention-item lp-attention-item--warning',
      'lp-attention-item lp-attention-item--info',
      'lp-attention-item lp-attention-item--info',
    ]);
  });

  it('says the status is incomplete instead of claiming nothing needs attention', async () => {
    vi.useRealTimers();
    const failure: Failure = {
      kind: 'forbidden',
      code: 'FORBIDDEN',
      message: { text: 'principal may not READ_OPS' },
      detail: { key: 'failure.forbidden' },
    };
    vi.mocked(readOpsSummary).mockResolvedValueOnce(failure);

    renderHome();

    expect(await screen.findByText(/状态不完整/)).toBeTruthy();
    expect(screen.queryByText(/系统运行正常/)).toBeNull();
  });
});

describe('home KPI links', () => {
  it('uses native anchors with the screen each number belongs to', async () => {
    const { container } = renderHome();
    await flush();

    const links = [...container.querySelectorAll<HTMLAnchorElement>('a.lp-kpi-link')];
    expect(links.map((link) => link.getAttribute('href'))).toEqual([
      '#/agents',
      '#/agents',
      '#/audit/ops',
      '#/alerts/rules',
      '#/builds/configs',
      '#/audit/chain',
    ]);
    expect(links).toHaveLength(6);
    expect(container.querySelector('[role="link"]')).toBeNull();
    expect(container.querySelector('[tabindex="0"].lp-kpi-card')).toBeNull();
  });
});

describe('home tabs', () => {
  it('writes the tab into the hash, restores it, and keeps it when the window changes', async () => {
    renderHome();
    await flush();

    expect(window.location.hash).toBe('#/home/30/overview');

    fireEvent.click(screen.getByRole('tab', { name: '图表' }));
    expect(window.location.hash).toBe('#/home/30/charts');
    expect(screen.getByText('趋势')).toBeTruthy();

    fireEvent.click(screen.getByText('7 天'));
    expect(window.location.hash).toBe('#/home/7/charts');

    fireEvent.click(screen.getByRole('tab', { name: '概览' }));
    expect(window.location.hash).toBe('#/home/7/overview');
  });
});

describe('home polling', () => {
  it('polls only the two summaries while work is in flight', async () => {
    vi.mocked(readOpsSummary).mockResolvedValue({ ...SUMMARY, inFlightTransfers: 1 });
    renderHome();
    await flush();

    expect(readOpsSummary).toHaveBeenCalledTimes(1);
    expect(readAlertSummary).toHaveBeenCalledTimes(1);

    await act(async () => {
      vi.advanceTimersByTime(5_000);
      await Promise.resolve();
    });

    expect(readOpsSummary).toHaveBeenCalledTimes(2);
    expect(readAlertSummary).toHaveBeenCalledTimes(2);
    expect(readUsage).toHaveBeenCalledTimes(1);
    expect(listAgentLabels).toHaveBeenCalledTimes(1);
    expect(readAuditTail).toHaveBeenCalledTimes(1);
    expect(readAuditHealth).toHaveBeenCalledTimes(1);
    expect(listAgents).not.toHaveBeenCalled();
    expect(listAlertRules).not.toHaveBeenCalled();
    expect(listAlertDeliveries).not.toHaveBeenCalled();
  });

  it('keeps polling while a delivery is pending', async () => {
    vi.mocked(readAlertSummary).mockResolvedValue({
      ...ALERT_SUMMARY,
      deliveries: { total: 1, byStatus: { PENDING: 1, SENT: 0, DEAD: 0 } },
    });
    renderHome();
    await flush();

    await act(async () => {
      vi.advanceTimersByTime(5_000);
      await Promise.resolve();
    });

    expect(readOpsSummary).toHaveBeenCalledTimes(2);
    expect(readAlertSummary).toHaveBeenCalledTimes(2);
    expect(listAlertDeliveries).not.toHaveBeenCalled();
  });

  it('reloads the whole page when the window changes', async () => {
    renderHome();
    await flush();

    await act(async () => {
      window.history.replaceState(null, '', '#/home/7');
      window.dispatchEvent(new HashChangeEvent('hashchange'));
      await Promise.resolve();
    });

    expect(readUsage).toHaveBeenCalledTimes(2);
    expect(readUsage).toHaveBeenLastCalledWith(7);
  });

  it('keeps the previous numbers and fills the failure slot when a poll fails', async () => {
    const failure: Failure = {
      kind: 'unreachable',
      code: 'UNAVAILABLE',
      message: { text: 'the control plane is restarting' },
      detail: { key: 'failure.unavailable' },
    };
    vi.mocked(readOpsSummary)
      .mockResolvedValueOnce({ ...SUMMARY, agents: 7, inFlightTransfers: 1 })
      .mockResolvedValueOnce(failure);

    const { container } = renderHome();
    await flush();
    expect(container.querySelector('a.lp-kpi-link')?.textContent).toContain('7');

    await act(async () => {
      vi.advanceTimersByTime(5_000);
      await Promise.resolve();
    });

    expect(readOpsSummary).toHaveBeenCalledTimes(2);
    // The old number is still there: a failed poll means an older answer, not a missing one.
    expect(container.querySelector('a.lp-kpi-link')?.textContent).toContain('7');
    expect(screen.getByText(/状态不完整/)).toBeTruthy();
  });
});
