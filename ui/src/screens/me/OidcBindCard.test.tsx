// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, type Mock, vi } from 'vitest';
import type { Failure } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { OidcBindCard } from './OidcBindCard';
import * as bindFlow from './oidcBindFlow';

/**
 * The explicit binding door. A deployment without OIDC never draws the card; with it, the start
 * is a CSRF-bearing POST whose answer is navigated to as a whole page, and the tab leaves a marker so the
 * callback's failure redirect can be told from a refused sign-in. A refused start navigates nowhere.
 */

function answered(status: number, body: object): Response {
  return new Response(JSON.stringify(body), { status });
}

type Handler = (url: string, init?: RequestInit) => Promise<Response>;
let handler: Handler;
let goToIssuer: Mock<(url: string) => void>;

beforeEach(() => {
  window.sessionStorage.removeItem('lightningpom-oidc-bind');
  handler = async () => answered(404, {});
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: RequestInit) => handler(url, init)),
  );
  // jsdom's Location is unforgeable, so the navigation seam is the flow module's own handoff function.
  goToIssuer = vi.fn<(url: string) => void>();
  vi.spyOn(bindFlow, 'goToIssuer').mockImplementation(goToIssuer);
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  window.sessionStorage.removeItem('lightningpom-oidc-bind');
});

function reporter() {
  const slots = new Map<string, Mock<(answer: Failure | null) => void>>();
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

function renderCard(report: Reporter) {
  return render(
    <FailureReporterProvider report={report}>
      <OidcBindCard />
    </FailureReporterProvider>,
  );
}

describe('the enterprise binding card', () => {
  it('does not exist on a deployment without OIDC', async () => {
    handler = async (url) =>
      url === '/api/v1/oidc/status'
        ? answered(200, { enabled: false, displayName: '' })
        : answered(404, {});

    renderCard(reporter().report);

    await waitFor(() => expect(screen.queryByText('企业登录绑定')).toBeNull());
  });

  it('starts the bind with a POST and hands the page to the issuer URL', async () => {
    let start: { method: string | undefined; csrf: string | undefined } | null = null;
    handler = async (url, init) => {
      if (url === '/api/v1/oidc/status') {
        return answered(200, { enabled: true, displayName: 'Acme SSO' });
      }
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/me/oidc-bind') {
        start = {
          method: init?.method,
          csrf: new Headers(init?.headers).get('X-CSRF') ?? undefined,
        };
        return answered(200, { redirectUrl: 'https://sso.example.com/auth?state=s1' });
      }
      return answered(404, {});
    };
    const user = userEvent.setup();

    renderCard(reporter().report);
    await user.click(await screen.findByRole('button', { name: '绑定企业身份' }));

    await waitFor(() =>
      expect(goToIssuer).toHaveBeenCalledWith('https://sso.example.com/auth?state=s1'),
    );
    expect(start).toMatchObject({ method: 'POST', csrf: 't1' });
    // The marker is what lets the shell read the callback's failure as a bind's, not a sign-in's.
    expect(window.sessionStorage.getItem('lightningpom-oidc-bind')).not.toBeNull();
  });

  it('reports an unreachable issuer without navigating, and takes the marker back', async () => {
    handler = async (url) => {
      if (url === '/api/v1/oidc/status') {
        return answered(200, { enabled: true, displayName: 'Acme SSO' });
      }
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/me/oidc-bind') {
        return answered(503, {
          error: 'the OIDC provider is not reachable',
          code: 'SSO_UNAVAILABLE',
        });
      }
      return answered(404, {});
    };
    const { report, slots } = reporter();
    const user = userEvent.setup();

    renderCard(report);
    await user.click(await screen.findByRole('button', { name: '绑定企业身份' }));

    await waitFor(() =>
      expect(slots.get('me-oidc-bind')?.mock.calls.at(-1)?.[0]).toMatchObject({
        kind: 'unreachable',
        code: 'SSO_UNAVAILABLE',
      }),
    );
    expect(goToIssuer).not.toHaveBeenCalled();
    expect(window.sessionStorage.getItem('lightningpom-oidc-bind')).toBeNull();
  });
});
