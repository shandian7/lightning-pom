// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import {
  act,
  cleanup,
  fireEvent,
  render as rtlRender,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import type { ReactNode } from 'react';
import { GrantAll } from '../test/permissions';

// Production wraps every screen in a PermissionProvider; the fallback fails closed, so a bare render
// supplies the whole surface here to let gated buttons appear (see src/test/permissions.tsx).
const render = (ui: ReactNode) => rtlRender(<GrantAll>{ui}</GrantAll>);
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AlertsScreen } from './Alerts';
import type { Reporter } from '../components/FailureAlert';
import { FailureReporterProvider } from '../components/FailureReporter';

const RULE = {
  id: 'rule-1',
  name: 'agents stale',
  type: 'AGENT_STALE',
  severity: 'WARNING',
  enabled: true,
  params: { staleMinutes: 15 },
  repeatMinutes: 60,
  resolveAfterClean: 2,
  notifyOnResolve: true,
  silentUntilEpochMillis: null,
  ownerUserIds: ['00000000-0000-0000-0000-000000000001'],
  channelIds: ['channel-1'],
  createdBy: 'operator',
  createdAtEpochMillis: Date.parse('2026-11-16T00:00:00Z'),
  updatedBy: 'operator',
  updatedAtEpochMillis: Date.parse('2026-11-16T00:00:00Z'),
};

const CHANNEL = {
  id: 'channel-1',
  name: 'ops webhook',
  kind: 'WEBHOOK',
  provider: 'GENERIC',
  endpointHint: 'hooks.example.com',
  enabled: true,
  createdBy: 'operator',
  createdAtEpochMillis: Date.parse('2026-11-16T00:00:00Z'),
  updatedBy: 'operator',
  updatedAtEpochMillis: Date.parse('2026-11-16T00:00:00Z'),
};

const write = vi.fn();
const report: Reporter = () => write;
let calls: { url: string; method: string }[] = [];
let refuseRules = false;
// The rule filter is a server-side read, so "this rule has no events" arrives as an empty page for the
// filtered URL. The stub answers empty only when the query carries the rule.
let emptyFilteredEvents = false;

function json(body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status: 200,
    headers: { 'Content-Type': 'application/json' },
  });
}

function pageOf(records: unknown[]): object {
  return { records, total: records.length, size: 20, current: 1, pages: 1 };
}

beforeEach(() => {
  calls = [];
  refuseRules = false;
  emptyFilteredEvents = false;
  write.mockClear();
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string | URL, init?: RequestInit) => {
      const text = String(url);
      calls.push({ url: text, method: init?.method ?? 'GET' });
      if (text === '/api/v1/csrf') {
        return Promise.resolve(json({ token: 't1', headerName: 'X-CSRF' }));
      }
      if (text.includes('/alert-rules?') && !text.includes('/preview')) {
        if (refuseRules) {
          refuseRules = false;
          return Promise.resolve(
            new Response(
              JSON.stringify({ error: 'principal may not READ_ALERTS', code: 'FORBIDDEN' }),
              { status: 403, headers: { 'Content-Type': 'application/json' } },
            ),
          );
        }
        return Promise.resolve(json(pageOf([RULE])));
      }
      if (text.includes('/alert-channels?')) {
        return Promise.resolve(json(pageOf([CHANNEL])));
      }
      if (text.includes('/alert-events?')) {
        if (emptyFilteredEvents && text.includes('ruleId=')) {
          return Promise.resolve(json(pageOf([])));
        }
        return Promise.resolve(
          json(
            pageOf([
              {
                id: 'event-1',
                tenant: '00000000-0000-0000-0000-000000000001',
                ruleId: 'rule-1',
                targetKey: 'agent-1',
                state: 'FIRING',
                value: '15',
                threshold: '10',
                dataUntrusted: false,
                evaluatedAtEpochMillis: Date.parse('2026-11-16T00:00:00Z'),
                evaluatorInstance: 'instance-1',
              },
            ]),
          ),
        );
      }
      if (text.includes('/alert-deliveries?')) {
        return Promise.resolve(
          json(
            pageOf([
              {
                id: 'delivery-1',
                tenant: '00000000-0000-0000-0000-000000000001',
                eventId: 'event-1',
                channelId: 'channel-1',
                kind: 'ALERT',
                status: 'DEAD',
                attempts: 5,
                resendCount: 0,
                nextAttemptAtEpochMillis: Date.parse('2026-11-16T00:00:00Z'),
                lastAttemptAtEpochMillis: Date.parse('2026-11-16T00:00:00Z'),
                lastError: 'HTTP 500',
                createdAtEpochMillis: Date.parse('2026-11-16T00:00:00Z'),
              },
            ]),
          ),
        );
      }
      if (text.includes('/preview')) {
        return Promise.resolve(
          json({
            ruleId: 'rule-1',
            evaluatedAtEpochMillis: Date.parse('2026-11-16T00:00:00Z'),
            complete: true,
            candidates: [{ targetKey: 'agent-1', value: '15', threshold: '10', verdict: 'TRUE' }],
          }),
        );
      }
      if (text.includes('/resend')) {
        return Promise.resolve(json({ id: 'delivery-1' }));
      }
      throw new Error(`unrouted fetch: ${text}`);
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  // The tab is a hash segment now; jsdom keeps it across a file.
  window.location.hash = '';
});

describe('the alert console', () => {
  it('renders rules and channels and previews a rule', async () => {
    render(
      <FailureReporterProvider report={report}>
        <AlertsScreen />
      </FailureReporterProvider>,
    );

    await screen.findByText('agents stale');

    fireEvent.click(screen.getByRole('button', { name: /试\s*算/ }));
    await screen.findByText('TRUE');
    expect(calls.some((call) => call.url.includes('/preview'))).toBe(true);
  });

  it('lists events and resends a dead delivery', async () => {
    render(
      <FailureReporterProvider report={report}>
        <AlertsScreen />
      </FailureReporterProvider>,
    );
    await screen.findByText('agents stale');

    fireEvent.click(screen.getByRole('tab', { name: '事件' }));
    await screen.findByText('触发中');
    expect(screen.getByText('instance-1')).toBeTruthy();

    fireEvent.click(screen.getByRole('tab', { name: '投递' }));
    // The status chart's legend names the same buckets as the table, so both surfaces carry the word.
    expect((await screen.findAllByText('死信')).length).toBeGreaterThan(0);
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: /重\s*发/ }));
      await Promise.resolve();
    });
    // Resending pokes an external channel, so it confirms first: the popconfirm carries the same label.
    const confirmResend = screen.getAllByRole('button', { name: /重\s*发/ }).at(-1);
    if (confirmResend === undefined) {
      throw new Error('the resend confirm did not open');
    }
    await act(async () => {
      fireEvent.click(confirmResend);
      await Promise.resolve();
    });
    expect(calls.some((call) => call.url.includes('/resend'))).toBe(true);
  });

  it('restores the delivery status from the home attention link', async () => {
    window.location.hash = '#/alerts/deliveries/status/DEAD';
    render(
      <FailureReporterProvider report={report}>
        <AlertsScreen />
      </FailureReporterProvider>,
    );

    expect(await screen.findByText(/状态筛选只作用于已载入的页/)).toBeTruthy();
    expect(screen.getByText(/本页 1 \/ 1 条命中/)).toBeTruthy();
  });

  it('says when the rule filter matched no event and clears it again', async () => {
    emptyFilteredEvents = true;
    render(
      <FailureReporterProvider report={report}>
        <AlertsScreen />
      </FailureReporterProvider>,
    );
    await screen.findByText('agents stale');

    fireEvent.click(screen.getByRole('tab', { name: '事件' }));
    const picker = await screen.findByLabelText('按规则过滤');
    fireEvent.mouseDown(picker.closest('.ant-select-selector') ?? picker);
    const options = await waitFor(() => {
      const dropdown = document.querySelector(
        '.ant-select-dropdown:not(.ant-select-dropdown-hidden)',
      );
      expect(dropdown).not.toBeNull();
      return dropdown as HTMLElement;
    });
    fireEvent.click(within(options).getByText('agents stale'));

    expect(await screen.findByText('该规则下没有告警事件；清除筛选可查看全部事件。')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: '清除筛选' }));
    // Clearing drops the ruleId from the query, and the unfiltered page answers with the event again.
    await screen.findByText('触发中');
    expect(
      calls.some((call) => call.url.includes('/alert-events?') && !call.url.includes('ruleId=')),
    ).toBe(true);
  });

  it('keeps a refused rules read on the rules pane and retries it there', async () => {
    refuseRules = true;
    render(
      <FailureReporterProvider report={report}>
        <AlertsScreen />
      </FailureReporterProvider>,
    );

    expect(await screen.findByText('这个账号在当前租户里做不了这件事')).toBeTruthy();
    const reads = calls.filter((call) => call.url.includes('/alert-rules?')).length;
    expect(reads).toBe(1);

    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));

    await screen.findByText('agents stale');
    await waitFor(() =>
      expect(calls.filter((call) => call.url.includes('/alert-rules?')).length).toBe(reads + 1),
    );
    expect(screen.queryByText('这个账号在当前租户里做不了这件事')).toBeNull();
  });
});
