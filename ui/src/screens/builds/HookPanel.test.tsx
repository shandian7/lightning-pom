// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, type Mock, vi } from 'vitest';
import type { BuildConfigView, Failure } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { HookPanel } from './HookPanel';

/**
 * The webhook door's drawer: the trigger URL is the public door's address, the set is a PUT that
 * carries the secret once and never reads it back, and the clear is a DELETE behind a confirmation. The
 * form refuses a short secret before any request leaves, because the control plane would refuse it too.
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

const CONFIG: BuildConfigView = {
  id: 'cfg-1',
  name: 'widget',
  type: 'SHELL',
  repositoryId: 'repo-1',
  branch: 'main',
  buildCommand: 'mvn -B package',
  dockerfile: null,
  imageTag: null,
  artifactPaths: ['target/app.jar'],
  retentionDays: 14,
  scheduleCron: null,
  newCommitOnly: false,
  updatedAtEpochMillis: 1_700_000_000_000,
};

const SECRET = 'a-very-long-door-secret-0123456789';

function secretInput(): HTMLInputElement {
  const input = document.querySelector('#secret');
  if (!(input instanceof HTMLInputElement)) {
    throw new Error('the drawer did not render its secret input');
  }
  return input;
}

describe('the webhook door panel', () => {
  it('shows the public trigger URL of this configuration', async () => {
    render(
      <FailureReporterProvider report={reporter().report}>
        <HookPanel config={CONFIG} />
      </FailureReporterProvider>,
    );

    expect(
      await screen.findByText(`${window.location.origin}/api/v1/build-hooks/cfg-1`),
    ).toBeTruthy();
    expect(screen.getByText(/HMAC-SHA256/)).toBeTruthy();
  });

  it('sets the door with a PUT that carries the secret once, and keeps it on screen to copy', async () => {
    let putBody: string | null = null;
    let putCsrf: string | undefined;
    handler = async (url, init) => {
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/build-configs/cfg-1/hook' && init?.method === 'PUT') {
        putBody = String(init.body);
        putCsrf = new Headers(init.headers).get('X-CSRF') ?? undefined;
        return new Response(null, { status: 204 });
      }
      return answered(404, {});
    };
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={reporter().report}>
        <HookPanel config={CONFIG} />
      </FailureReporterProvider>,
    );
    await user.type(secretInput(), SECRET);
    await user.click(screen.getByRole('button', { name: /装门/ }));

    await waitFor(() => expect(putBody).not.toBeNull());
    expect(JSON.parse(putBody ?? '{}')).toEqual({ secret: SECRET });
    expect(putCsrf).toBe('t1');
    await screen.findByText(/已装门（或已轮换）/);
    // The plaintext exists only here after a successful set: the field keeps it for the password manager.
    expect(secretInput().value).toBe(SECRET);
  });

  it('refuses a short secret without sending anything', async () => {
    let writes = 0;
    handler = async (url, init) => {
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (init?.method === 'PUT' || init?.method === 'DELETE') {
        writes += 1;
      }
      return answered(404, {});
    };
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={reporter().report}>
        <HookPanel config={CONFIG} />
      </FailureReporterProvider>,
    );
    await user.type(secretInput(), 'too-short');
    await user.click(screen.getByRole('button', { name: /装门/ }));

    await screen.findByText('门密钥至少 16 字');
    expect(writes).toBe(0);
  });

  it('generates a secret inside the door bounds', async () => {
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={reporter().report}>
        <HookPanel config={CONFIG} />
      </FailureReporterProvider>,
    );
    await user.click(screen.getByRole('button', { name: '随机生成' }));

    const value = secretInput().value;
    expect(value.length).toBeGreaterThanOrEqual(16);
    expect(value.length).toBeLessThanOrEqual(256);
  });

  it('clears the door with a DELETE behind a confirmation', async () => {
    let deleted = 0;
    handler = async (url, init) => {
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/build-configs/cfg-1/hook' && init?.method === 'DELETE') {
        deleted += 1;
        return new Response(null, { status: 204 });
      }
      return answered(404, {});
    };
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={reporter().report}>
        <HookPanel config={CONFIG} />
      </FailureReporterProvider>,
    );
    await user.click(screen.getByRole('button', { name: /拆\s*门/ }));
    const overlay = await screen.findByText('拆掉这扇 WebHook 门？');
    const confirm = within(overlay.closest('.ant-popconfirm') as HTMLElement).getByRole('button', {
      name: /拆\s*门/,
    });
    await user.click(confirm);

    await waitFor(() => expect(deleted).toBe(1));
    await screen.findByText('已拆门；触发地址不再受理。');
  });

  it('reports a refused set into its own slot and claims nothing', async () => {
    handler = async (url, init) => {
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/build-configs/cfg-1/hook' && init?.method === 'PUT') {
        return answered(404, {
          error: 'no build configuration cfg-1 in this tenant',
          code: 'NOT_FOUND',
        });
      }
      return answered(404, {});
    };
    const { report, slots } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <HookPanel config={CONFIG} />
      </FailureReporterProvider>,
    );
    await user.type(secretInput(), SECRET);
    await user.click(screen.getByRole('button', { name: /装门/ }));

    await waitFor(() =>
      expect(slots.get('build-hook-write')?.mock.calls.at(-1)?.[0]).toMatchObject({
        code: 'NOT_FOUND',
      }),
    );
    expect(screen.queryByText(/已装门/)).toBeNull();
  });
});
