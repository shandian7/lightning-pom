// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { App, tabFromHash } from './App';

/**
 * The tenant switch is only honest if the console re-reads who it is afterwards. This holds the failure
 * half: the control plane accepted the move and the follow-up /session read did not answer, so the old
 * Principal is no longer something the console can vouch for.
 */

function answered(status: number, body: object): Response {
  return new Response(JSON.stringify(body), { status });
}

type Handler = (url: string, init?: RequestInit) => Promise<Response>;
let handler: Handler;

const PERMISSIONS = {
  userId: 'u-1',
  tenantId: 't-1',
  platformAdmin: false,
  roles: [],
  actions: [],
  menus: ['home', 'agents', 'assets', 'scripts', 'builds', 'audit', 'org', 'me'],
  buttons: [
    'agents.enroll',
    'agents.revoke',
    'agents.dispatch',
    'agents.abort',
    'assets.create',
    'assets.files',
    'assets.terminal',
    'scripts.create',
    'builds.create',
    'builds.run',
    'builds.cancel',
    'transfers.cancel',
    'org.invite',
    'org.roles',
  ],
  scopes: {},
};

beforeEach(() => {
  // A tab click writes the fragment, and jsdom keeps window.location across tests in one file:
  // without this reset the next render starts on the previous test's screen.
  window.history.replaceState({}, '', '/');
  handler = async () => answered(404, {});
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: RequestInit) =>
      url === '/api/v1/me/permissions'
        ? Promise.resolve(answered(200, PERMISSIONS))
        : handler(url, init),
    ),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe('a tenant switch whose session re-read fails', () => {
  // The coverage run is much slower on the 2-vCPU CI than here (measured 2026-11-19: the whole suite
  // took 16s locally and 234s there, ~15x; this test took 1.2s locally). The find/wait calls get 10s
  // each so a loaded runner is not reported as a logic bug; a console that really keeps the old
  // Principal still fails when the final waitFor expires. 30s is the whole-test budget.
  it('does not keep the previous Principal on screen', { timeout: 30_000 }, async () => {
    let sessions = 0;
    handler = async (url) => {
      if (url === '/api/v1/session') {
        sessions += 1;
        return sessions === 1
          ? answered(200, {
              id: 'u-1',
              tenant: 't-1',
              roles: ['OWNER'],
              passwordChangeRequired: false,
              mfaEnrolled: false,
              mfaEnrollmentRequired: false,
              mfaVerifyRequired: false,
              displayName: 'Lightning 操作员',
            })
          : answered(503, { error: 'the control plane cannot answer right now' });
      }
      if (url === '/api/v1/agents') {
        return answered(200, { records: [], truncated: false });
      }
      if (url.startsWith('/api/v1/tenants?')) {
        return answered(200, {
          records: [
            { tenant: 't-1', displayName: null, roles: ['OWNER'], current: true, status: 'ACTIVE' },
            {
              tenant: 't-2',
              displayName: 'Second',
              roles: ['OPERATOR'],
              current: false,
              status: 'ACTIVE',
            },
          ],
          truncated: false,
        });
      }
      if (url === '/api/v1/tenants/select') {
        return answered(200, { tenant: 't-2', roles: ['OPERATOR'], current: true });
      }
      if (url === '/api/v1/tenants/members') {
        return answered(200, { records: [], truncated: false });
      }
      if (url === '/api/v1/tenants/members/former') {
        return answered(200, { members: [], complete: true, eventsRead: 0 });
      }
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      return answered(404, {});
    };
    const user = userEvent.setup({ delay: null });

    render(<App />);

    await screen.findByText('租户与成员', {}, { timeout: 10_000 });
    const tenantSelect = await screen.findByRole('combobox', {}, { timeout: 10_000 });
    await user.click(tenantSelect);
    await user.click(await screen.findByText('Second', {}, { timeout: 10_000 }));
    await user.click(await screen.findByRole('button', { name: '确认切换' }, { timeout: 10_000 }));

    await waitFor(
      () => expect(document.querySelector('input[autocomplete="username"]')).not.toBeNull(),
      { timeout: 10_000 },
    );
    expect(screen.queryByText('租户与成员')).toBeNull();
  });
});

/**
 * The card has two ways in and they are not the same fact: the session itself can come back owing a change,
 * or a read made while the operator is working can be refused because an administrator moved the password.
 * Two sentences were chosen for them; these two cases hold that choice in the repository instead of only in the
 * one-off browser scripts the round that wrote it left outside the build.
 */
describe('the rotation card says which way the account came to owe a change', () => {
  const ME = {
    id: 'u-1',
    tenant: 't-1',
    roles: ['OWNER'],
    mfaEnrolled: false,
    mfaEnrollmentRequired: false,
    mfaVerifyRequired: false,
    displayName: 'Lightning 操作员',
  };
  const trail = { events: [], eventsRead: 0, complete: true };

  it('says somebody else set it when the session itself is the source', async () => {
    handler = async (url) => {
      if (url === '/api/v1/session') {
        return answered(200, { ...ME, passwordChangeRequired: true });
      }
      if (url === '/api/v1/me/events') {
        return answered(200, trail);
      }
      return answered(404, {});
    };

    render(<App />);

    expect(await screen.findByText(/这个账号的口令是别人替你设的/)).toBeTruthy();
    expect(screen.queryByText(/这个口令在你使用期间被管理员重置了/)).toBeNull();
  });

  it('says an administrator reset it when a read is refused mid-session', async () => {
    handler = async (url) => {
      if (url === '/api/v1/session') {
        return answered(200, { ...ME, passwordChangeRequired: false });
      }
      // The landing screen's first read is the ops summary; refusing it is what a session that owes a
      // rotation sees on any work route, and the screen that answers it is the app shell, not Home.
      if (url.startsWith('/api/v1/ops')) {
        return answered(403, { error: 'rotate first', code: 'PASSWORD_CHANGE_REQUIRED' });
      }
      if (url === '/api/v1/me/events') {
        return answered(200, trail);
      }
      return answered(404, {});
    };

    render(<App />);

    expect(await screen.findByText(/这个口令在你使用期间被管理员重置了/)).toBeTruthy();
    expect(screen.queryByText(/这个账号的口令是别人替你设的/)).toBeNull();
  });
});

/**
 * The OIDC session's unfinished second factor is a real screen, not an alert: the session exists but every work
 * route is refused, so the card is the only thing the console can honestly show. The failure redirect has the
 * opposite shape - nothing is signed in, and the reason belongs to the server's log.
 */
describe('an OIDC sign-in that still owes its second factor', () => {
  const ME = {
    id: 'u-1',
    tenant: 't-1',
    roles: ['OWNER'],
    passwordChangeRequired: false,
    mfaEnrolled: true,
    mfaEnrollmentRequired: false,
    mfaVerifyRequired: false,
    displayName: 'Lightning 操作员',
  };

  it('asks for the code and enters the console only after the follow-up session read', async () => {
    let sessions = 0;
    handler = async (url) => {
      if (url === '/api/v1/session') {
        sessions += 1;
        return answered(200, { ...ME, mfaVerifyRequired: sessions === 1 });
      }
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't-1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/session/mfa/verify') {
        return new Response(null, { status: 204 });
      }
      if (url === '/api/v1/agents') {
        return answered(200, { records: [], truncated: false, total: 0 });
      }
      return answered(404, {});
    };
    const user = userEvent.setup();

    render(<App />);

    expect(await screen.findByText('完成二次验证')).toBeTruthy();
    const input = document.querySelector('#code');
    if (!(input instanceof HTMLInputElement)) {
      expect.fail('the verification card did not render its input');
    }
    await user.type(input, '123456');
    await user.click(screen.getByRole('button', { name: '验证并进入' }));

    expect((await screen.findAllByText('机器')).length).toBeGreaterThan(0);
    expect(sessions).toBe(2);
  });

  it('reports a failed external sign-in on the signed-out screen and clears the URL', async () => {
    window.history.replaceState({}, '', '/?oidc=failed');
    handler = async (url) => (url === '/api/v1/session' ? answered(401, {}) : answered(404, {}));

    render(<App />);

    expect(await screen.findByText(/企业登录没有完成/)).toBeTruthy();
    expect(window.location.search).toBe('');
    window.history.replaceState({}, '', '/');
  });

  it('maps a fragment to a screen and falls back to home for anything unknown', () => {
    expect(tabFromHash('#/home')).toBe('home');
    expect(tabFromHash('#/assets')).toBe('assets');
    expect(tabFromHash('#audit')).toBe('audit');
    expect(tabFromHash('')).toBe('home');
    expect(tabFromHash('#/not-a-screen')).toBe('home');
    // A screen may own segments after its name; the first segment is still the tab.
    expect(tabFromHash('#/org/settings')).toBe('org');
    expect(tabFromHash('#/agents/ag-1/docker')).toBe('agents');
  });
});

/**
 * The bind callback lands on the same `/?oidc=...` redirect as the sign-in callback, but the two are
 * different facts: a bound identity is a success the signed-in console shows on the account screen, and a
 * refused bind must not kick a live session back to the sign-in gate. The tab's bind marker tells them apart.
 */
describe('the OIDC bind callback landing', () => {
  const ME = {
    id: 'u-1',
    tenant: 't-1',
    roles: ['OWNER'],
    passwordChangeRequired: false,
    mfaEnrolled: true,
    mfaEnrollmentRequired: false,
    mfaVerifyRequired: false,
    displayName: 'Lightning 操作员',
  };

  beforeEach(() => {
    window.sessionStorage.removeItem('lightningpom-oidc-bind');
  });

  afterEach(() => {
    window.sessionStorage.removeItem('lightningpom-oidc-bind');
  });

  it('shows the bound notice on the account screen and clears the URL', async () => {
    window.history.replaceState({}, '', '/?oidc=bound');
    window.sessionStorage.setItem('lightningpom-oidc-bind', String(Date.now()));
    handler = async (url) => {
      if (url === '/api/v1/session') {
        return answered(200, ME);
      }
      if (url === '/api/v1/me/events') {
        return answered(200, { events: [], eventsRead: 0, complete: true });
      }
      if (url === '/api/v1/session/mfa') {
        return answered(200, { enrolled: true, pending: false, required: true });
      }
      if (url === '/api/v1/oidc/status') {
        return answered(200, { enabled: true, displayName: 'Acme SSO' });
      }
      return answered(404, {});
    };

    render(<App />);

    expect(await screen.findByText(/企业身份已绑定到当前账号/)).toBeTruthy();
    expect(await screen.findByText('企业登录绑定')).toBeTruthy();
    expect(window.location.search).toBe('');
    expect(window.sessionStorage.getItem('lightningpom-oidc-bind')).toBeNull();
  });

  it('keeps a live session signed in when the bind flow is the one that failed', async () => {
    window.history.replaceState({}, '', '/?oidc=failed');
    window.sessionStorage.setItem('lightningpom-oidc-bind', String(Date.now()));
    handler = async (url) => {
      if (url === '/api/v1/session') {
        return answered(200, ME);
      }
      if (url === '/api/v1/agents') {
        return answered(200, { records: [], truncated: false, total: 0 });
      }
      return answered(404, {});
    };

    render(<App />);

    expect(await screen.findByText(/企业身份绑定没有完成/)).toBeTruthy();
    expect((await screen.findAllByText('机器')).length).toBeGreaterThan(0);
    expect(screen.queryByText('登录名')).toBeNull();
    expect(window.location.search).toBe('');
  });
});
