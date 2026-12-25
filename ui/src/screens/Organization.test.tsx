// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render as rtlRender, screen, waitFor, within } from '@testing-library/react';
import type { ReactNode } from 'react';
import { GrantAll } from '../test/permissions';

// Production wraps every screen in a PermissionProvider; the fallback fails closed, so a bare render
// supplies the whole surface here to let gated buttons appear (see src/test/permissions.tsx).
const render = (ui: ReactNode) => rtlRender(<GrantAll>{ui}</GrantAll>);
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { OrganizationScreen } from './Organization';
import type { Failure } from '../api/api';
import type { Reporter } from '../components/FailureAlert';
import { FailureReporterProvider } from '../components/FailureReporter';

/**
 * Two decisions the sixth screen was built on, in front of a mocked control plane:
 *  - the roster and the former-members read keep separate answers, so a refused read cannot be erased by
 *    an answered one inside the same React batch (the third screen's measured defect), and a refusal is
 *    rendered beside its table rather than pushed into the shell's alert region;
 *  - a successful tenant switch hands control back to App, which re-reads /session; the console does
 *    not keep showing the old tenant's Principal while the server enforces the new one.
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

/** The App's slot factory is stable per owner; a fresh mock per render would hide a shared-slot regression. */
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

const MEMBER = {
  id: 'u-1',
  loginName: 'owner-login',
  displayName: 'Owner',
  roles: ['OWNER'],
  status: 'ACTIVE',
  passwordChangeRequired: false,
  mfaEnrolled: false,
};

describe('a refused read stays beside its own table', () => {
  it('shows the roster while the former-members read is refused with FORBIDDEN', async () => {
    handler = async (url) => {
      if (url === '/api/v1/tenants') {
        return answered(200, {
          records: [
            { tenant: 't-1', displayName: null, roles: ['OWNER'], current: true, status: 'ACTIVE' },
          ],
          truncated: false,
        });
      }
      if (url === '/api/v1/tenants/members') {
        return answered(200, { records: [MEMBER], truncated: false });
      }
      if (url === '/api/v1/tenants/members/former') {
        return answered(403, { error: 'principal may not READ_MEMBERSHIP', code: 'FORBIDDEN' });
      }
      if (url === '/api/v1/sessions') {
        return answered(200, { records: [], truncated: false, total: 0 });
      }
      return answered(404, {});
    };
    const { report, slots } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <OrganizationScreen />
      </FailureReporterProvider>,
    );

    await screen.findByText('owner-login');
    await waitFor(() => {
      expect(slots.get('org-members')?.mock.calls.length).toBeGreaterThan(0);
    });
    // A FORBIDDEN read is a card-sized problem now: the shell keeps only session-level refusals.
    expect(slots.get('org-members')?.mock.calls.at(-1)?.[0]).toBeNull();
    expect(slots.get('org-former')).toBeUndefined();
    await screen.findByText('FORBIDDEN');
    expect(screen.getByText('owner-login')).toBeTruthy();
  });

  it('re-reads the refused table when the inline retry is pressed', async () => {
    let formerCalls = 0;
    handler = async (url) => {
      if (url === '/api/v1/tenants') {
        return answered(200, {
          records: [
            { tenant: 't-1', displayName: null, roles: ['OWNER'], current: true, status: 'ACTIVE' },
          ],
          truncated: false,
        });
      }
      if (url === '/api/v1/tenants/members') {
        return answered(200, { records: [MEMBER], truncated: false });
      }
      if (url === '/api/v1/tenants/members/former') {
        formerCalls += 1;
        return formerCalls === 1
          ? answered(403, { error: 'principal may not READ_MEMBERSHIP', code: 'FORBIDDEN' })
          : answered(200, { members: [], complete: true, eventsRead: 0 });
      }
      if (url === '/api/v1/sessions') {
        return answered(200, { records: [], truncated: false, total: 0 });
      }
      return answered(404, {});
    };
    const { report } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <OrganizationScreen />
      </FailureReporterProvider>,
    );

    await screen.findByText('FORBIDDEN');
    await user.click(screen.getByRole('button', { name: /重\s*试/ }));

    await waitFor(() => expect(formerCalls).toBe(2));
    await waitFor(() => expect(screen.queryByText('FORBIDDEN')).toBeNull());
  });
});

describe('a refused read', () => {
  it('does not claim the roster is empty when it could not be read', async () => {
    handler = async (url) => {
      if (url === '/api/v1/tenants') {
        return answered(200, {
          records: [
            { tenant: 't-1', displayName: null, roles: ['OWNER'], current: true, status: 'ACTIVE' },
          ],
          truncated: false,
        });
      }
      if (url === '/api/v1/tenants/members') {
        return answered(403, { error: 'principal may not READ_MEMBERSHIP', code: 'FORBIDDEN' });
      }
      if (url === '/api/v1/tenants/members/former') {
        return answered(200, { members: [], complete: true, eventsRead: 0 });
      }
      if (url === '/api/v1/sessions') {
        return answered(200, { records: [], truncated: false, total: 0 });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <OrganizationScreen />
      </FailureReporterProvider>,
    );

    await screen.findByText('没读到名册');
    expect(screen.queryByText('这个租户的名册是空的')).toBeNull();
  });
});

describe('granting a membership', () => {
  it('can name an account this tenant has never seen by login name, and sends only that', async () => {
    let granted: unknown = null;
    handler = async (url, init) => {
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/tenants') {
        return answered(200, {
          records: [
            { tenant: 't-1', displayName: null, roles: ['OWNER'], current: true, status: 'ACTIVE' },
          ],
          truncated: false,
        });
      }
      if (url === '/api/v1/tenants/members/former') {
        return answered(200, { members: [], complete: true, eventsRead: 0 });
      }
      if (url === '/api/v1/sessions') {
        return answered(200, { records: [], truncated: false, total: 0 });
      }
      if (url === '/api/v1/tenants/members' && init?.method === 'POST') {
        granted = JSON.parse(String(init.body));
        return new Response(null, { status: 204 });
      }
      if (url === '/api/v1/tenants/members') {
        return answered(200, { records: [], truncated: false });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <OrganizationScreen />
      </FailureReporterProvider>,
    );

    const user = userEvent.setup();
    const card = (await screen.findByText('授予角色')).closest('.ant-card');
    if (card === null) {
      expect.fail('the grant form is not inside a card');
    }
    const form = within(card as HTMLElement);

    await user.click(form.getByText('登录名'));
    const loginName = (card as HTMLElement).querySelector('#loginName');
    if (!(loginName instanceof HTMLInputElement)) {
      expect.fail('the grant form rendered no login-name input');
    }
    await user.type(loginName, 'never-seen');
    const roles = (card as HTMLElement).querySelector('#roles');
    if (!(roles instanceof HTMLInputElement)) {
      expect.fail('the grant form rendered no role selector');
    }
    await user.click(roles);
    await user.click(await screen.findByText('OBSERVER'));
    await user.click(form.getByRole('button', { name: /授\s*予/ }));

    await waitFor(() => expect(granted).toEqual({ loginName: 'never-seen', roles: ['OBSERVER'] }));
  });
});

describe('resetting a member second factor', () => {
  it('posts the roster id after a confirmation', async () => {
    let reset: unknown = null;
    handler = async (url, init) => {
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/tenants') {
        return answered(200, {
          records: [
            { tenant: 't-1', displayName: null, roles: ['OWNER'], current: true, status: 'ACTIVE' },
          ],
          truncated: false,
        });
      }
      if (url === '/api/v1/tenants/members' && init?.method === 'POST') {
        return new Response(null, { status: 204 });
      }
      if (url === '/api/v1/tenants/members') {
        return answered(200, { records: [{ ...MEMBER, mfaEnrolled: true }], truncated: false });
      }
      if (url === '/api/v1/tenants/members/former') {
        return answered(200, { members: [], complete: true, eventsRead: 0 });
      }
      if (url === '/api/v1/sessions') {
        return answered(200, { records: [], truncated: false, total: 0 });
      }
      if (url === '/api/v1/users/mfa/reset') {
        reset = JSON.parse(String(init?.body));
        return new Response(null, { status: 204 });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <OrganizationScreen />
      </FailureReporterProvider>,
    );

    const user = userEvent.setup();
    const buttons = await screen.findAllByRole('button', { name: '重置 MFA' });
    await user.click(lastOf(buttons));
    const confirm = await screen.findAllByRole('button', { name: '重置 MFA' });
    await user.click(lastOf(confirm));

    await waitFor(() => expect(reset).toEqual({ userId: 'u-1' }));
    await screen.findByText('二次验证已重置');
  });
});

/** findAllByRole has found at least one button; the check is for the compiler, not the screen. */
function lastOf(buttons: HTMLElement[]): HTMLElement {
  const last = buttons.at(-1);
  if (last === undefined) {
    throw new Error('the reset button is not on screen');
  }
  return last;
}

describe('creating an account', () => {
  it('refuses a mismatched confirmation before calling the server', async () => {
    let created: unknown = null;
    handler = async (url, init) => {
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/tenants') {
        return answered(200, {
          records: [
            { tenant: 't-1', displayName: null, roles: ['OWNER'], current: true, status: 'ACTIVE' },
          ],
          truncated: false,
        });
      }
      if (url === '/api/v1/tenants/members') {
        return answered(200, { records: [MEMBER], truncated: false });
      }
      if (url === '/api/v1/tenants/members/former') {
        return answered(200, { members: [], complete: true, eventsRead: 0 });
      }
      if (url === '/api/v1/sessions') {
        return answered(200, { records: [], truncated: false, total: 0 });
      }
      if (url === '/api/v1/users' && init?.method === 'POST') {
        created = JSON.parse(String(init.body));
        return new Response(null, { status: 204 });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <OrganizationScreen />
      </FailureReporterProvider>,
    );

    const user = userEvent.setup();
    const card = (await screen.findByText('新建账号')).closest('.ant-card');
    if (card === null) {
      expect.fail('the create form is not inside a card');
    }
    const form = within(card as HTMLElement);
    await user.type(form.getByLabelText('登录名'), 'new-person');
    await user.type(form.getByLabelText('显示名'), 'New Person');
    await user.type(form.getByLabelText('初始口令'), 'a-long-password');
    await user.type(form.getByLabelText('再输一次口令'), 'a-long-passwerd');
    await user.click(form.getByRole('button', { name: /新建账号/ }));

    await screen.findByText('两次输入的口令不一样');
    expect(created).toBeNull();
  });

  it('refuses an initial password shorter than the control plane accepts', async () => {
    handler = async (url) => {
      if (url === '/api/v1/tenants') {
        return answered(200, {
          records: [
            { tenant: 't-1', displayName: null, roles: ['OWNER'], current: true, status: 'ACTIVE' },
          ],
          truncated: false,
        });
      }
      if (url === '/api/v1/tenants/members') {
        return answered(200, { records: [MEMBER], truncated: false });
      }
      if (url === '/api/v1/tenants/members/former') {
        return answered(200, { members: [], complete: true, eventsRead: 0 });
      }
      if (url === '/api/v1/sessions') {
        return answered(200, { records: [], truncated: false, total: 0 });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <OrganizationScreen />
      </FailureReporterProvider>,
    );

    const user = userEvent.setup();
    const card = (await screen.findByText('新建账号')).closest('.ant-card');
    if (card === null) {
      expect.fail('the create form is not inside a card');
    }
    const form = within(card as HTMLElement);
    await user.type(form.getByLabelText('登录名'), 'new-person');
    await user.type(form.getByLabelText('显示名'), 'New Person');
    await user.type(form.getByLabelText('初始口令'), 'short');
    await user.type(form.getByLabelText('再输一次口令'), 'short');
    await user.click(form.getByRole('button', { name: /新建账号/ }));

    await screen.findByText('口令至少 12 个字符');
  });
});

describe('setting a member password', () => {
  const passwordHandler =
    (onReset: (body: unknown) => void): Handler =>
    async (url, init) => {
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/tenants') {
        return answered(200, {
          records: [
            { tenant: 't-1', displayName: null, roles: ['OWNER'], current: true, status: 'ACTIVE' },
          ],
          truncated: false,
        });
      }
      if (url === '/api/v1/tenants/members') {
        return answered(200, { records: [MEMBER], truncated: false });
      }
      if (url === '/api/v1/tenants/members/former') {
        return answered(200, { members: [], complete: true, eventsRead: 0 });
      }
      if (url === '/api/v1/sessions') {
        return answered(200, { records: [], truncated: false, total: 0 });
      }
      if (url === '/api/v1/users/password/reset') {
        onReset(JSON.parse(String(init?.body)));
        return new Response(null, { status: 204 });
      }
      return answered(404, {});
    };

  async function openReset(user: ReturnType<typeof userEvent.setup>) {
    await user.click(await screen.findByRole('button', { name: '重置口令' }));
    const dialog = await screen.findByText('给 owner-login 换一道新口令');
    const modal = dialog.closest('.ant-modal');
    if (modal === null) {
      expect.fail('the reset dialog did not open');
    }
    return modal as HTMLElement;
  }

  it('refuses a password shorter than the control plane accepts', async () => {
    let reset: unknown = null;
    handler = passwordHandler((body) => {
      reset = body;
    });
    const { report } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <OrganizationScreen />
      </FailureReporterProvider>,
    );

    const user = userEvent.setup();
    const modal = await openReset(user);
    await user.type(within(modal).getByLabelText('口令'), 'short');
    await user.type(within(modal).getByLabelText('再输一次口令'), 'short');
    await user.click(within(modal).getByRole('button', { name: /重\s*置/ }));

    await screen.findByText('口令至少 12 个字符');
    expect(reset).toBeNull();
  });

  it('posts the new password once both fields agree', async () => {
    let reset: unknown = null;
    handler = passwordHandler((body) => {
      reset = body;
    });
    const { report } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <OrganizationScreen />
      </FailureReporterProvider>,
    );

    const user = userEvent.setup();
    const modal = await openReset(user);
    await user.type(within(modal).getByLabelText('口令'), 'a-long-password');
    await user.type(within(modal).getByLabelText('再输一次口令'), 'a-long-password');
    await user.click(within(modal).getByRole('button', { name: /重\s*置/ }));

    await waitFor(() => expect(reset).toEqual({ userId: 'u-1', password: 'a-long-password' }));
  });
});

describe('unbinding a member enterprise identity', () => {
  const rosterHandler =
    (unbind: (init?: RequestInit) => Response): Handler =>
    async (url, init) => {
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/tenants') {
        return answered(200, {
          records: [
            { tenant: 't-1', displayName: null, roles: ['OWNER'], current: true, status: 'ACTIVE' },
          ],
          truncated: false,
        });
      }
      if (url === '/api/v1/tenants/members') {
        return answered(200, { records: [MEMBER], truncated: false });
      }
      if (url === '/api/v1/tenants/members/former') {
        return answered(200, { members: [], complete: true, eventsRead: 0 });
      }
      if (url === '/api/v1/sessions') {
        return answered(200, { records: [], truncated: false, total: 0 });
      }
      if (url === '/api/v1/users/oidc/unbind') {
        return unbind(init);
      }
      return answered(404, {});
    };

  it('posts the roster id and the issuer the operator named', async () => {
    let body: unknown = null;
    handler = rosterHandler((init) => {
      body = JSON.parse(String(init?.body));
      return new Response(null, { status: 204 });
    });
    const { report } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <OrganizationScreen />
      </FailureReporterProvider>,
    );

    await user.click(await screen.findByRole('button', { name: '解绑企业身份' }));
    const dialog = await screen.findByText('解绑 owner-login 的企业身份');
    const modal = dialog.closest('.ant-modal') as HTMLElement;
    await user.type(
      within(modal).getByLabelText('Issuer URL'),
      'https://sso.example.com/realms/acme',
    );
    await user.click(within(modal).getByRole('button', { name: /解\s*绑/ }));

    await waitFor(() =>
      expect(body).toEqual({ userId: 'u-1', issuer: 'https://sso.example.com/realms/acme' }),
    );
    await screen.findByText('已解绑企业身份，并结束了该账号的全部会话。');
  });

  it('keeps the form open on a refused unbind so the issuer can be corrected', async () => {
    handler = rosterHandler(() =>
      answered(400, {
        error: 'this account holds no binding for issuer https://wrong.example.com',
        code: 'INVALID_REQUEST',
      }),
    );
    const { report, slots } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <OrganizationScreen />
      </FailureReporterProvider>,
    );

    await user.click(await screen.findByRole('button', { name: '解绑企业身份' }));
    const dialog = await screen.findByText('解绑 owner-login 的企业身份');
    const modal = dialog.closest('.ant-modal') as HTMLElement;
    await user.type(within(modal).getByLabelText('Issuer URL'), 'https://wrong.example.com');
    await user.click(within(modal).getByRole('button', { name: /解\s*绑/ }));

    // A refused write is a card-sized problem: it stays beside the roster instead of being pushed into the
    // shell's alert region, which is reserved for session-level refusals.
    expect(await screen.findByText('INVALID_REQUEST')).toBeTruthy();
    // Nothing travelled to the shell's alert region: a non-session refusal is not escalated.
    expect(slots.get('org-member-write')?.mock.calls.at(-1)?.[0] ?? null).toBeNull();
    expect(within(modal).getByLabelText('Issuer URL')).toBeTruthy();
    expect(screen.queryByText('已解绑企业身份，并结束了该账号的全部会话。')).toBeNull();
  });
});
