// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { SignInCard, type SignInOutcome } from './SignInCard';

beforeEach(() => {
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => new Response('{}', { status: 404 })),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe('the sign-in card tenant chooser', () => {
  it('uses configured tenant names in a readonly selector, not a free-text field', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) =>
        url === '/api/v1/login/tenants'
          ? new Response(
              JSON.stringify({
                tenants: [
                  { tenant: 'tenant-a', displayName: 'Tenant A', standalone: false },
                  { tenant: 'tenant-b', displayName: 'Tenant B', standalone: false },
                ],
              }),
              { status: 200 },
            )
          : new Response('{}', { status: 404 }),
      ),
    );
    render(<SignInCard busy={false} initialTenant="tenant-a" onSignIn={vi.fn()} />);

    expect(await screen.findByText('Tenant A')).toBeTruthy();
    const tenant = screen.getByRole('combobox', { name: '租户' });
    expect(tenant.getAttribute('readonly')).not.toBeNull();
    expect(screen.queryByRole('textbox', { name: '租户' })).toBeNull();
  });
});

/**
 * The second step is the same card, not a new screen: the credentials stay in this component, and the second
 * submission carries them together with the code. These tests hold that the card asks for the code and keeps it
 * on screen when the code is refused.
 */
describe('the sign-in card when the account has a second factor', () => {
  it('asks for the code and re-submits the same credentials with it', async () => {
    const onSignIn = vi
      .fn<(...args: unknown[]) => Promise<SignInOutcome>>()
      .mockResolvedValueOnce('mfa')
      .mockResolvedValueOnce('signedIn');
    render(<SignInCard busy={false} initialTenant="tenant-a" onSignIn={onSignIn} />);

    const user = userEvent.setup();
    const loginName = document.querySelector('#loginName');
    const password = document.querySelector('#password');
    if (!(loginName instanceof HTMLInputElement) || !(password instanceof HTMLInputElement)) {
      expect.fail('the credentials form did not render its inputs');
    }
    expect(screen.getByDisplayValue(/独立部署/)).toBeTruthy();
    await user.type(loginName, 'alice');
    await user.type(password, 'secret-enough');
    await user.click(screen.getByRole('button', { name: /进入控制台/ }));

    await screen.findByText('输入验证码');
    const code = document.querySelector('#code');
    if (!(code instanceof HTMLInputElement)) {
      expect.fail('the code step did not render its input');
    }
    await user.type(code, '123456');
    await user.click(screen.getByRole('button', { name: '验证并登录' }));

    await waitFor(() => expect(onSignIn).toHaveBeenCalledTimes(2));
    // No directory answered in this test, so the card submits the deployment's own tenant (empty value);
    // a stale remembered id must never be sent.
    expect(onSignIn.mock.calls[0]?.[0]).toMatchObject({
      loginName: 'alice',
      password: 'secret-enough',
      tenant: '',
    });
    expect(onSignIn.mock.calls[1]?.[0]).toMatchObject({
      loginName: 'alice',
      password: 'secret-enough',
      tenant: '',
    });
    expect(onSignIn.mock.calls[1]?.[1]).toBe('123456');
  });

  it('stays on the code step when the code is refused', async () => {
    const onSignIn = vi
      .fn<(...args: unknown[]) => Promise<SignInOutcome>>()
      .mockResolvedValueOnce('mfa')
      .mockResolvedValueOnce('failed');
    render(<SignInCard busy={false} onSignIn={onSignIn} />);

    const user = userEvent.setup();
    const loginName = document.querySelector('#loginName');
    const password = document.querySelector('#password');
    if (!(loginName instanceof HTMLInputElement) || !(password instanceof HTMLInputElement)) {
      expect.fail('the credentials form did not render its inputs');
    }
    await user.type(loginName, 'alice');
    await user.type(password, 'secret-enough');
    await user.click(screen.getByRole('button', { name: /进入控制台/ }));
    await screen.findByText('输入验证码');

    const code = document.querySelector('#code');
    if (!(code instanceof HTMLInputElement)) {
      expect.fail('the code step did not render its input');
    }
    await user.type(code, '000000');
    await user.click(screen.getByRole('button', { name: '验证并登录' }));

    await waitFor(() => expect(onSignIn).toHaveBeenCalledTimes(2));
    expect(screen.getByText('输入验证码')).toBeTruthy();
  });

  it('signs into the tenant a well-formed ?tenant link names, even off the directory', async () => {
    const target = '00000000-0000-0000-0000-0000000000ff';
    window.history.replaceState({}, '', `/?tenant=${target}`);
    try {
      vi.stubGlobal(
        'fetch',
        vi.fn(async (_url: string) => new Response('{}', { status: 404 })),
      );
      const onSignIn = vi
        .fn<(...args: unknown[]) => Promise<SignInOutcome>>()
        .mockResolvedValueOnce('signedIn');
      render(<SignInCard busy={false} initialTenant={null} onSignIn={onSignIn} />);

      const user = userEvent.setup();
      const loginName = document.querySelector('#loginName');
      const password = document.querySelector('#password');
      if (!(loginName instanceof HTMLInputElement) || !(password instanceof HTMLInputElement)) {
        expect.fail('the credentials form did not render its inputs');
      }
      await user.type(loginName, 'alice');
      await user.type(password, 'secret-enough');
      await user.click(screen.getByRole('button', { name: /进入控制台/ }));

      await waitFor(() => expect(onSignIn).toHaveBeenCalledTimes(1));
      expect(onSignIn.mock.calls[0]?.[0]).toMatchObject({ tenant: target });
    } finally {
      window.history.replaceState({}, '', '/');
    }
  });
});

/**
 * The external-issuer button is driven by the server's answer, not by a build-time flag: a deployment that has not
 * configured OIDC must not offer a link that answers 404, and one that has must send the whole page to the
 * control plane so the browser can follow the issuer's redirects itself.
 */
describe('the sign-in card when the deployment has an external issuer', () => {
  it('draws the button only when the status says so, and links to the authorize route', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) =>
        url === '/api/v1/oidc/status'
          ? new Response(JSON.stringify({ enabled: true, displayName: 'Test SSO' }), {
              status: 200,
            })
          : new Response('{}', { status: 404 }),
      ),
    );
    render(<SignInCard busy={false} onSignIn={vi.fn()} />);

    const link = await screen.findByRole('link', { name: '使用 Test SSO 登录' });
    expect(link.getAttribute('href')).toBe('/api/v1/oidc/authorize');
  });

  it('draws no button when the status is disabled or unreadable', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) =>
        url === '/api/v1/oidc/status'
          ? new Response(JSON.stringify({ enabled: false, displayName: 'Test SSO' }), {
              status: 200,
            })
          : new Response('{}', { status: 404 }),
      ),
    );
    render(<SignInCard busy={false} onSignIn={vi.fn()} />);

    await screen.findByRole('button', { name: /进入控制台/ });
    expect(screen.queryByRole('link')).toBeNull();
  });
});
