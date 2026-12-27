// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { PermissionView } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { PermissionProvider } from '../../permissions/PermissionProvider';
import { PERMISSIVE } from '../../test/permissions';
import { PipelineTriggers } from './PipelineTriggers';

const calls: { url: string; method: string; body?: string | undefined }[] = [];
const failure = vi.fn();
const report: Reporter = () => failure;

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

beforeEach(() => {
  calls.length = 0;
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string | URL, init?: RequestInit) => {
      const text = String(url);
      calls.push({
        url: text,
        method: init?.method ?? 'GET',
        body: init?.body as string | undefined,
      });
      if (url === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
      if (text.endsWith('/triggers') && (!init?.method || init.method === 'GET')) return json([]);
      if (text.endsWith('/triggers/hook') && init?.method === 'PUT') {
        return json({
          trigger: {
            id: 'hook-1',
            kind: 'HOOK',
            enabled: true,
            minIntervalSeconds: 0,
            secretConfigured: true,
          },
          secret: 'one-time-secret',
        });
      }
      return json([]);
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  document.querySelectorAll('.ant-modal-root, .ant-select-dropdown').forEach((element) => {
    element.remove();
  });
  vi.restoreAllMocks();
});

function renderTriggers() {
  const permissions: PermissionView = { ...PERMISSIVE, actions: PERMISSIVE.actions };
  return render(
    <PermissionProvider tenant="t-1" loader={async () => permissions}>
      <FailureReporterProvider report={report}>
        <PipelineTriggers definitionId="pipeline-1" />
      </FailureReporterProvider>
    </PermissionProvider>,
  );
}

describe('pipeline triggers', () => {
  it('creates a webhook and shows its one-time secret', async () => {
    renderTriggers();
    await screen.findAllByText('未配置');
    await userEvent.click(screen.getByRole('button', { name: '创建 Webhook' }));
    await waitFor(() => expect(screen.getByDisplayValue('one-time-secret')).toBeTruthy());
    expect(calls.some((call) => call.url.endsWith('/triggers/hook') && call.method === 'PUT')).toBe(
      true,
    );
  });

  // The whole-suite CI run spawns one worker per file; on a loaded runner the antd motion
  // updates can delay this save past the 5s default. Give it room instead of racing it.
  it('saves a cron expression and IANA timezone', { timeout: 15000 }, async () => {
    renderTriggers();
    await screen.findAllByText('未配置');
    fireEvent.change(screen.getByLabelText('Cron 表达式'), { target: { value: '0 * * * *' } });
    // The timezone is an antd Select, not a text input: drive it through the real popup so the
    // chosen option reaches the form instead of merely typing into the search input.
    await userEvent.click(screen.getByLabelText('IANA 时区'));
    await userEvent.click(await screen.findByRole('option', { name: /Asia\/Shanghai/ }));
    const save = (await screen.findAllByRole('button', { name: /保\s*存/ }))[0];
    if (!save) throw new Error('cron save button missing');
    await userEvent.click(save);
    await waitFor(() =>
      expect(
        calls.some(
          (call) =>
            call.url.endsWith('/triggers/cron') &&
            call.method === 'PUT' &&
            call.body?.includes('Asia/Shanghai'),
        ),
      ).toBe(true),
    );
  });

  it('keeps a failed trigger read beside the panel and re-reads on retry', async () => {
    let fail = true;
    let reads = 0;
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string | URL, init?: RequestInit) => {
        const text = String(url);
        if (text === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
        if (text.endsWith('/triggers') && (!init?.method || init.method === 'GET')) {
          reads += 1;
          if (fail) {
            fail = false;
            return json({ error: 'control plane down', code: 'INTERNAL_ERROR' }, 500);
          }
          return json([]);
        }
        return json([]);
      }),
    );
    renderTriggers();

    expect(await screen.findByText('control plane down')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    await waitFor(() => expect(screen.queryByText('control plane down')).toBeNull());
    expect(reads).toBe(2);
  });
});
