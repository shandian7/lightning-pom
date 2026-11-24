import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { App } from './App';

/**
 * App keeps exactly one piece of routing after the shell split: the tab, named in the URL fragment. These
 * tests hold both directions - the menu picking a screen writes the fragment, and a fragment already in the
 * URL picks the screen on first paint - because a split that moved either into a child would still render
 * every screen and quietly lose deep links.
 */

const PRINCIPAL = {
  id: 'u-1',
  tenant: 't-1',
  roles: ['OWNER'],
  passwordChangeRequired: false,
  mfaEnrolled: false,
  mfaEnrollmentRequired: false,
  mfaVerifyRequired: false,
};

function answered(status: number, body: object): Response {
  return new Response(JSON.stringify(body), { status });
}

type Handler = (url: string) => Promise<Response>;
let handler: Handler;

const PERMISSIONS = {
  userId: 'u-1',
  tenantId: 't-1',
  platformAdmin: false,
  roles: [],
  actions: [],
  menus: ['agents', 'assets', 'scripts', 'builds', 'audit', 'org', 'me'],
  buttons: [],
  scopes: {},
};

beforeEach(() => {
  // jsdom keeps window.location across the tests in one file; without this reset a later test would start
  // on the previous fragment.
  window.history.replaceState({}, '', '/');
  handler = async () => answered(404, {});
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string) =>
      url === '/api/v1/me/permissions' ? Promise.resolve(answered(200, PERMISSIONS)) : handler(url),
    ),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  window.history.replaceState({}, '', '/');
});

/** A session that lands in the console, with the agents screen answering an empty list. */
const consoleSession = async (url: string): Promise<Response> => {
  if (url === '/api/v1/session') {
    return answered(200, PRINCIPAL);
  }
  if (url === '/api/v1/agents') {
    return answered(200, { records: [], truncated: false, total: 0 });
  }
  return answered(404, {});
};

describe('the tab fragment', () => {
  it('writes the fragment the menu picks', async () => {
    handler = consoleSession;
    const user = userEvent.setup();

    render(<App />);

    await screen.findByText('审计与运维');
    await user.click(screen.getByText('审计与运维'));

    expect(window.location.hash).toBe('#/audit');
  });

  it('opens the screen a fragment already names', async () => {
    window.history.replaceState({}, '', '/#/me');
    handler = async (url) =>
      url === '/api/v1/session' ? answered(200, PRINCIPAL) : answered(404, {});

    render(<App />);

    // The "my account" branch is the one screen that is not lazily loaded, so its identity card is the
    // evidence that the initial fragment selected it rather than leaving the console on agents.
    expect(await screen.findByText('已登录')).toBeTruthy();
  });

  it('falls back to the machines screen for a fragment no screen owns', async () => {
    window.history.replaceState({}, '', '/#/not-a-screen');
    handler = consoleSession;

    render(<App />);

    // The menu marks the screen it is showing; an unknown fragment must leave the historical default
    // selected instead of rendering nothing.
    const selected = await screen.findAllByRole('menuitem');
    const current = selected.find((item) => item.className.includes('ant-menu-item-selected'));
    expect(current?.textContent).toContain('机器');
  });
});
