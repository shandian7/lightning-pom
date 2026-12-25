// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { SessionsCard } from './SessionsCard';
import type { Failure } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';

/**
 * The sessions card is the console's first reader of the two session routes. What it can get wrong on
 * its own is the same shape the other lists guard: an unreadable list must not be shown as an empty one, and
 * the eviction is a write - it takes a CSRF key first and treats 204 as the whole answer.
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
  vi.unstubAllGlobals();
});

function reporter() {
  const slots = new Map<string, ReturnType<typeof vi.fn<(answer: Failure | null) => void>>>();
  const report: Reporter = (owner: string) => {
    let write = slots.get(owner);
    if (write === undefined) {
      write = vi.fn<(answer: Failure | null) => void>();
      slots.set(owner, write);
    }
    return write;
  };
  return { report, slots };
}

const SESSION = {
  id: 's-1',
  userId: 'u-1',
  loginName: 'owner-login',
  displayName: 'Owner',
  createdAtEpochMillis: Date.parse('2026-11-12T02:00:00Z'),
  lastSeenAtEpochMillis: Date.parse('2026-11-12T02:10:00Z'),
};

describe('the online sessions read', () => {
  it('shows who is signed in and when they were last active', async () => {
    handler = async (url) => {
      if (url === '/api/v1/sessions') {
        return answered(200, { records: [SESSION], truncated: false, total: 1 });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <SessionsCard />
      </FailureReporterProvider>,
    );

    await screen.findByText('owner-login');
    // The scrollable table renders a hidden measure row that repeats the header cells, so the headers
    // are queried by their columnheader role, which only the real header row carries.
    expect(screen.getByRole('columnheader', { name: '最近活动' })).toBeTruthy();
    expect(screen.getByRole('columnheader', { name: '登录于' })).toBeTruthy();
  });

  it('does not claim there are no sessions when the read is refused', async () => {
    handler = async (url) => {
      if (url === '/api/v1/sessions') {
        return answered(403, { error: 'principal may not READ_SESSIONS', code: 'FORBIDDEN' });
      }
      return answered(404, {});
    };
    const { report, slots } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <SessionsCard />
      </FailureReporterProvider>,
    );

    await screen.findByText('没读到在线会话');
    expect(screen.queryByText('这个租户最近 30 分钟没有活动中的会话')).toBeNull();
    // The refusal is rendered beside the table; the shell owns only session-level refusals.
    await screen.findByText('FORBIDDEN');
    expect(slots.get('org-sessions')?.mock.calls.at(-1)?.[0]).toBeNull();
  });

  it('sends a session-level refusal to the shell rather than the table', async () => {
    handler = async (url) => {
      if (url === '/api/v1/sessions') {
        return answered(401, { error: 'not signed in', code: 'NOT_SIGNED_IN' });
      }
      return answered(404, {});
    };
    const { report, slots } = reporter();

    const { container } = render(
      <FailureReporterProvider report={report}>
        <SessionsCard />
      </FailureReporterProvider>,
    );

    await waitFor(() =>
      expect(slots.get('org-sessions')?.mock.calls.at(-1)?.[0]).toMatchObject({
        kind: 'credentials',
      }),
    );
    // The shell owns sign-out, so the card must not also paint the refusal.
    expect(container.querySelector('.lp-inline-failures')).toBeNull();
  });

  it('reads the list again when the inline retry is pressed', async () => {
    let reads = 0;
    handler = async (url) => {
      if (url === '/api/v1/sessions') {
        reads += 1;
        return reads === 1
          ? answered(403, { error: 'principal may not READ_SESSIONS', code: 'FORBIDDEN' })
          : answered(200, { records: [SESSION], truncated: false, total: 1 });
      }
      return answered(404, {});
    };
    const { report } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <SessionsCard />
      </FailureReporterProvider>,
    );

    await screen.findByText('FORBIDDEN');
    await user.click(screen.getByRole('button', { name: /重\s*试/ }));

    await screen.findByText('owner-login');
    expect(reads).toBe(2);
    expect(screen.queryByText('FORBIDDEN')).toBeNull();
  });
});

describe('evicting a session', () => {
  it('takes a CSRF key, deletes by the public id, and reads the list again', async () => {
    const deleted: { path: string; method?: string; csrf?: string | null }[] = [];
    handler = async (url, init) => {
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/sessions') {
        return answered(200, {
          records: deleted.length === 0 ? [SESSION] : [],
          truncated: false,
          total: deleted.length === 0 ? 1 : 0,
        });
      }
      if (url === '/api/v1/sessions/s-1' && init?.method === 'DELETE') {
        deleted.push({
          path: url,
          method: init.method,
          csrf: new Headers(init.headers).get('X-CSRF'),
        });
        return new Response(null, { status: 204 });
      }
      return answered(404, {});
    };
    const { report, slots } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <SessionsCard />
      </FailureReporterProvider>,
    );

    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: /逐\s*出/ }));
    await user.click(await screen.findByRole('button', { name: '确认逐出' }));

    await waitFor(() => expect(deleted).toHaveLength(1));
    expect(deleted[0]).toMatchObject({
      path: '/api/v1/sessions/s-1',
      method: 'DELETE',
      csrf: 't1',
    });
    await screen.findByText('会话已逐出');
    await waitFor(() => expect(screen.queryByText('owner-login')).toBeNull());
    expect(slots.get('org-session-write')?.mock.calls.at(-1)?.[0]).toBeNull();
  });

  it('keeps the refusal sentence when the eviction is not allowed', async () => {
    handler = async (url, init) => {
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/sessions') {
        return answered(200, { records: [SESSION], truncated: false, total: 1 });
      }
      if (url === '/api/v1/sessions/s-1' && init?.method === 'DELETE') {
        return answered(400, { error: 'no such session', code: 'INVALID_REQUEST' });
      }
      return answered(404, {});
    };
    const { report, slots } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <SessionsCard />
      </FailureReporterProvider>,
    );

    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: /逐\s*出/ }));
    await user.click(await screen.findByRole('button', { name: '确认逐出' }));

    await waitFor(() =>
      expect(slots.get('org-session-write')?.mock.calls.at(-1)?.[0]).toMatchObject({
        code: 'INVALID_REQUEST',
      }),
    );
    expect(screen.queryByText('会话已逐出')).toBeNull();
  });
});
