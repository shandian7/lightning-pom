// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, renderHook, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Failure } from '../api/api';
import { useSessionMachine } from './useSessionMachine';

/**
 * The session state machine is the console's most load-bearing wiring - every screen's refusal can move it -
 * so it is driven here directly rather than only through the rendered App. What is pinned: a first paint
 * that is merely signed out says nothing, a control plane that cannot answer does say something, a read
 * refused for an owed password change becomes the rotate screen with the right reason, and a lost credential
 * returns to the gate instead of leaving a dead screen behind.
 */

const PRINCIPAL = {
  id: 'u-1',
  tenant: 't-1',
  roles: ['OWNER'],
  passwordChangeRequired: false,
  mfaEnrolled: false,
  mfaEnrollmentRequired: false,
  mfaVerifyRequired: false,
  displayName: 'Lightning 操作员',
};

const OWED: Failure = {
  kind: 'forbidden',
  code: 'PASSWORD_CHANGE_REQUIRED',
  message: { text: 'rotate first' },
};

const SIGNED_OUT: Failure = {
  kind: 'credentials',
  code: 'NOT_SIGNED_IN',
  message: { text: 'signed out' },
};

function answered(status: number, body: object): Response {
  return new Response(JSON.stringify(body), { status });
}

type Handler = (url: string) => Promise<Response>;
let handler: Handler;

beforeEach(() => {
  window.history.replaceState({}, '', '/');
  window.sessionStorage.clear();
  handler = async () => answered(404, {});
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string) => handler(url)),
  );
});

afterEach(() => {
  vi.unstubAllGlobals();
  window.sessionStorage.clear();
  window.history.replaceState({}, '', '/');
});

const signedIn = async (url: string): Promise<Response> =>
  url === '/api/v1/session' ? answered(200, PRINCIPAL) : answered(404, {});

describe('the session machine', () => {
  it('reads a first-paint 401 as signed out and reports nothing', async () => {
    handler = async () => answered(401, {});

    const { result } = renderHook(() => useSessionMachine());

    await waitFor(() => expect(result.current.screen.stage).toBe('signedOut'));
    expect(result.current.failures.session).toBeUndefined();
  });

  it('remembers the probed tenant for the next password sign-in', async () => {
    handler = signedIn;

    const { result } = renderHook(() => useSessionMachine());

    await waitFor(() => expect(result.current.screen.stage).toBe('signedIn'));
    expect(result.current.lastTenant).toBe('t-1');
    expect(window.sessionStorage.getItem('lightningpom.lastTenant')).toBe('t-1');
  });

  it('keeps the last tenant after sign-out so a non-standalone account can sign in again', async () => {
    handler = async (url) =>
      url === '/api/v1/session'
        ? answered(200, PRINCIPAL)
        : url === '/api/v1/csrf'
          ? answered(200, { token: 'csrf-1', headerName: 'X-CSRF' })
          : url === '/api/v1/logout'
            ? new Response(null, { status: 204 })
            : answered(404, {});
    const { result } = renderHook(() => useSessionMachine());
    await waitFor(() => expect(result.current.screen.stage).toBe('signedIn'));

    await act(() => result.current.onSignOut());

    expect(result.current.screen.stage).toBe('signedOut');
    expect(result.current.lastTenant).toBe('t-1');
    expect(window.sessionStorage.getItem('lightningpom.lastTenant')).toBe('t-1');
  });

  it('reports a control plane that cannot answer the probe, even though the screen is signed out', async () => {
    handler = async () => answered(503, { error: 'no session', code: 'AGENT_UNREACHABLE' });

    const { result } = renderHook(() => useSessionMachine());

    await waitFor(() => expect(result.current.screen.stage).toBe('signedOut'));
    expect(result.current.failures.session?.kind).toBe('agent');
  });

  it('replays the session after a restart so the gate does not ask for the password again', async () => {
    handler = async () => {
      throw new Error('connection refused');
    };
    const { result } = renderHook(() => useSessionMachine());
    await waitFor(() => expect(result.current.screen.stage).toBe('signedOut'));
    expect(result.current.failures.session?.kind).toBe('unreachable');

    // The platform is back, and the session cookie was never revoked by a restart.
    handler = signedIn;
    await act(async () => {
      await result.current.onReconnected();
    });

    expect(result.current.screen.stage).toBe('signedIn');
    expect(result.current.failures.session).toBeUndefined();
  });

  it('keeps a signed-in shell on its screen when the re-read is still unanswered', async () => {
    handler = signedIn;
    const { result } = renderHook(() => useSessionMachine());
    await waitFor(() => expect(result.current.screen.stage).toBe('signedIn'));

    handler = async () => {
      throw new Error('connection refused');
    };
    await act(async () => {
      await result.current.onReconnected();
    });

    // Reachability came back but the session read did not: that is the wait continuing, not a refusal,
    // and the screen the operator is working on must not be thrown away for it.
    expect(result.current.screen.stage).toBe('signedIn');
    expect(result.current.failures.session?.kind).toBe('unreachable');
  });

  it('puts a session that owes an MFA enrollment on the enrollment card, not in the console', async () => {
    handler = async (url) =>
      url === '/api/v1/session'
        ? answered(200, { ...PRINCIPAL, mfaEnrollmentRequired: true })
        : answered(404, {});

    const { result } = renderHook(() => useSessionMachine());

    await waitFor(() => expect(result.current.screen.stage).toBe('mustEnrollMfa'));
  });

  it('moves a signed-in shell to the rotate card when a work read says the password must change', async () => {
    handler = signedIn;
    const { result } = renderHook(() => useSessionMachine());
    await waitFor(() => expect(result.current.screen.stage).toBe('signedIn'));

    act(() => {
      result.current.report('agents')(OWED);
    });

    expect(result.current.screen).toMatchObject({ stage: 'mustRotate', why: 'refused' });
    expect(result.current.failures.agents).toBe(OWED);
  });

  it('returns to the gate when a work read is answered as a lost credential', async () => {
    handler = signedIn;
    const { result } = renderHook(() => useSessionMachine());
    await waitFor(() => expect(result.current.screen.stage).toBe('signedIn'));

    act(() => {
      result.current.report('agents')(SIGNED_OUT);
    });

    expect(result.current.screen.stage).toBe('signedOut');
    expect(result.current.lastTenant).toBe('t-1');
    expect(result.current.failures.agents).toBe(SIGNED_OUT);
  });

  it('drops every alert slot when the shell says the old refusals no longer apply', async () => {
    handler = signedIn;
    const { result } = renderHook(() => useSessionMachine());
    await waitFor(() => expect(result.current.screen.stage).toBe('signedIn'));
    act(() => {
      result.current.report('agents')(OWED);
      result.current.report('ops')({
        kind: 'unknown',
        code: null,
        message: { key: 'failure.forbidden' },
      });
    });
    expect(Object.keys(result.current.failures)).toHaveLength(2);

    act(() => result.current.clearFailures());

    expect(result.current.failures).toEqual({});
  });

  it('reads the invitation out of the URL once and clears it when the operator discards it', async () => {
    window.history.replaceState({}, '', '/?code=invite-1');
    handler = async () => answered(401, {});

    const { result } = renderHook(() => useSessionMachine());
    await waitFor(() => expect(result.current.inviteCode).toBe('invite-1'));

    act(() => result.current.onDiscardInvite());

    expect(result.current.inviteCode).toBeNull();
    expect(window.location.search).toBe('');
  });
});
