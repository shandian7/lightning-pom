// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render as rtlRender, screen, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { GrantAll } from '../test/permissions';

// Production wraps every screen in a PermissionProvider; the fallback fails closed, so a bare render
// supplies the whole surface here to let gated buttons appear (see src/test/permissions.tsx).
const render = (ui: ReactNode) => rtlRender(<GrantAll>{ui}</GrantAll>);
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AssetsScreen } from './Assets';
import type { Failure } from '../api/api';
import type { Reporter } from '../components/FailureAlert';
import { FailureReporterProvider } from '../components/FailureReporter';

/**
 * Two facts the screen has to keep apart: a first-contact asset says "unpinned", and a refused list
 * says "could not be read" instead of "there are none". The probe path is the one place the screen
 * touches a host, and its success notice is what tells the operator a pin was written.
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
  // The hash is the router's state and jsdom keeps it across a file; a test that navigates would
  // otherwise leave the next one already inside a detail page.
  window.location.hash = '';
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

const ASSET = {
  id: 'a-1',
  name: 'edge-1',
  host: '10.0.0.1',
  port: 22,
  username: 'ops',
  authType: 'PASSWORD',
  hostKeyFingerprint: null as string | null,
  remark: null,
  createdAtEpochMillis: Date.parse('2026-11-09T12:00:00Z'),
  updatedAtEpochMillis: Date.parse('2026-11-09T12:00:00Z'),
};

describe('the asset list', () => {
  it('shows an unpinned asset and pins it on the first probe', async () => {
    let fingerprint = ASSET.hostKeyFingerprint;
    handler = async (url, init) => {
      if (url === '/api/v1/assets') {
        return answered(200, {
          records: [{ ...ASSET, hostKeyFingerprint: fingerprint }],
          truncated: false,
        });
      }
      if (url === '/api/v1/assets/a-1/probe' && init?.method === 'POST') {
        fingerprint = 'SHA-256:abc';
        return answered(200, { hostKeyFingerprint: fingerprint, pinnedNow: true });
      }
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <AssetsScreen />
      </FailureReporterProvider>,
    );

    await screen.findByText('edge-1');
    await userEvent.setup().click(screen.getByRole('button', { name: /详\s*情/ }));
    await screen.findByRole('button', { name: /返\s*回\s*资\s*产\s*列\s*表/ });
    expect((await screen.findAllByText('未钉')).length).toBeGreaterThan(0);

    // Ant Design puts a space between two Chinese characters: the accessible name is "探 测".
    await userEvent.setup().click(screen.getByRole('button', { name: /探\s*测/ }));

    await screen.findByText('已钉住主机指纹 SHA-256:abc');
    await waitFor(() => expect(screen.getByText('SHA-256:abc')).toBeTruthy());
    expect((await screen.findAllByText('已钉')).length).toBeGreaterThan(0);
  });

  it('does not claim the tenant has no assets when the read was refused', async () => {
    let reads = 0;
    handler = async (url) => {
      if (url === '/api/v1/assets') {
        reads += 1;
        return answered(403, { error: 'principal may not READ_ASSETS', code: 'FORBIDDEN' });
      }
      return answered(404, {});
    };
    const { report, slots } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <AssetsScreen />
      </FailureReporterProvider>,
    );

    await screen.findByText('没读到资产列表');
    expect(screen.queryByText('这个租户还没有资产')).toBeNull();
    // A refusal stays beside the table; the shell's slot is told nothing it has to act on.
    expect(screen.getByText('权限不足')).toBeTruthy();
    expect(slots.get('assets')?.mock.calls.at(-1)?.[0]).toBeNull();

    const before = reads;
    await userEvent.setup().click(screen.getByRole('button', { name: /重\s*试/ }));
    await waitFor(() => expect(reads).toBeGreaterThan(before));
  });

  it('retries a refused detail read on the page it failed on', async () => {
    window.location.hash = '#/assets/a-1/connection';
    let reads = 0;
    handler = async (url) => {
      if (url === '/api/v1/assets') {
        return answered(200, { records: [], truncated: false });
      }
      if (url === '/api/v1/assets/a-1') {
        reads += 1;
        return answered(500, { error: 'boom', code: 'INTERNAL' });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <AssetsScreen />
      </FailureReporterProvider>,
    );

    await screen.findByText('没读到这个资产');
    // The retry only exists because the refusal is rendered on the page, not only in the alert region.
    const retry = screen.getByRole('button', { name: /重\s*试/ });

    // The one-read-per-id guard must lift for a retry, or the page would stay unread forever.
    const before = reads;
    await userEvent.setup().click(retry);
    await waitFor(() => expect(reads).toBeGreaterThan(before));
  });

  it('offers a page per slice of the tenant total', async () => {
    handler = async (url) => {
      if (url === '/api/v1/assets') {
        return answered(200, { records: [ASSET], total: 3, size: 1, current: 1, pages: 3 });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <AssetsScreen />
      </FailureReporterProvider>,
    );

    await screen.findByText('edge-1');
    expect(screen.getByTitle('3')).toBeTruthy();
  });
});
