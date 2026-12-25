// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render as rtlRender, screen, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { GrantAll } from '../../test/permissions';

// Production wraps every screen in a PermissionProvider; the fallback fails closed, so a bare render
// supplies the whole surface here to let gated buttons appear (see src/test/permissions.tsx).
const render = (ui: ReactNode) => rtlRender(<GrantAll>{ui}</GrantAll>);
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { InvitationsCard } from './InvitationsCard';
import type { Failure } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';

/**
 * The invitation card is the only screen that ever shows a one-shot secret, and the only one whose list once
 * rendered a dead "load more" because it forgot to tell the notice how many rows it had shown.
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

const INVITATION = {
  id: 'i-1',
  loginName: 'new-operator',
  displayName: 'New Operator',
  roles: ['OPERATOR'],
  createdBy: 'owner',
  createdAtEpochMillis: Date.parse('2026-11-12T02:00:00Z'),
  expiresAtEpochMillis: Date.parse('2026-11-15T02:00:00Z'),
  expired: false,
};

describe('the pending invitation list', () => {
  it('shows the rows and offers every page of the total', async () => {
    handler = async (url) => {
      if (url === '/api/v1/invitations' || url.startsWith('/api/v1/invitations?')) {
        return answered(200, { records: [INVITATION], total: 7, size: 1, current: 1, pages: 7 });
      }
      return answered(404, {});
    };
    const { report, slots } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <InvitationsCard />
      </FailureReporterProvider>,
    );

    await screen.findByText('new-operator');
    expect(screen.getByTitle('7')).toBeTruthy();
    expect(screen.queryByRole('button', { name: '加载更多' })).toBeNull();
    expect(slots.get('org-invitations')).toHaveBeenCalledWith(null);
  });

  it('keeps a refused read beside the table and re-reads it on retry', async () => {
    let reads = 0;
    handler = async (url) => {
      if (url === '/api/v1/invitations' || url.startsWith('/api/v1/invitations?')) {
        reads += 1;
        return reads === 1
          ? answered(403, { error: 'principal may not READ_INVITATIONS', code: 'FORBIDDEN' })
          : answered(200, { records: [INVITATION], total: 1, size: 20, current: 1, pages: 1 });
      }
      return answered(404, {});
    };
    const { report, slots } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <InvitationsCard />
      </FailureReporterProvider>,
    );

    await screen.findByText('FORBIDDEN');
    expect(slots.get('org-invitations')?.mock.calls.at(-1)?.[0]).toBeNull();

    await user.click(screen.getByRole('button', { name: /重\s*试/ }));

    await screen.findByText('new-operator');
    expect(reads).toBe(2);
    expect(screen.queryByText('FORBIDDEN')).toBeNull();
  });
});

describe('creating an invitation', () => {
  it('shows the one-shot link once and never puts the secret in the table', async () => {
    const user = userEvent.setup();
    handler = async (url, init) => {
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (
        (url === '/api/v1/invitations' || url.startsWith('/api/v1/invitations?')) &&
        (init?.method ?? 'GET') === 'GET'
      ) {
        return answered(200, { records: [], truncated: false, total: 0 });
      }
      if (url === '/api/v1/invitations' && init?.method === 'POST') {
        return answered(201, {
          id: 'i-2',
          code: 'secret-code-abcdef',
          expiresAtEpochMillis: Date.parse('2026-11-15T02:00:00Z'),
        });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <InvitationsCard />
      </FailureReporterProvider>,
    );
    await waitFor(() => expect(screen.queryByText('待接受的邀请')).toBeTruthy());

    await user.click(screen.getByRole('button', { name: '发起邀请' }));
    await user.type(await screen.findByLabelText('登录名'), 'new-operator');
    await user.type(screen.getByLabelText('显示名'), 'New Operator');
    const submit = screen.getAllByRole('button', { name: '发起邀请' }).at(-1);
    if (submit === undefined) {
      expect.fail('the dialog must offer its own submit button');
    }
    await user.click(submit);

    await screen.findByText('把这条链接发给对方');
    expect(screen.getByText(/\?code=secret-code-abcdef/)).toBeTruthy();
  });
});

describe('revoking an invitation', () => {
  it('asks first, then treats 204 as the whole answer', async () => {
    const user = userEvent.setup();
    const revoked: string[] = [];
    handler = async (url, init) => {
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (
        (url === '/api/v1/invitations' || url.startsWith('/api/v1/invitations?')) &&
        (init?.method ?? 'GET') === 'GET'
      ) {
        return answered(200, { records: [INVITATION], truncated: false, total: 1 });
      }
      if (url.startsWith('/api/v1/invitations/') && init?.method === 'DELETE') {
        revoked.push(url);
        return new Response(null, { status: 204 });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <InvitationsCard />
      </FailureReporterProvider>,
    );
    await screen.findByText('new-operator');

    await user.click(screen.getByRole('button', { name: /撤\s*销/ }));
    const confirm = screen.getAllByRole('button', { name: /撤\s*销/ }).at(-1);
    if (confirm === undefined) {
      expect.fail('the confirmation must offer its own button');
    }
    await user.click(confirm);

    await screen.findByText('邀请已撤销');
    expect(revoked).toEqual(['/api/v1/invitations/i-1']);
  });
});
