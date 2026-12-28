// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ReactNode } from 'react';
import type { PermissionView } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { PermissionProvider } from '../../permissions/PermissionProvider';
import { PERMISSIVE } from '../../test/permissions';
import { PipelineAdmission } from './PipelineAdmission';

const QUEUE_ITEM = {
  id: 'queue-1',
  tenantId: 'tenant-1',
  subjectType: 'RUN',
  subjectId: 'run-1',
  runId: 'run-1',
  stageRunId: null,
  concurrencyKey: 'deploy-prod',
  priority: 5,
  state: 'WAITING',
  queuedAtEpochMillis: 1,
  expiresAtEpochMillis: 3600001,
  waitMillis: 12000,
};
const POLICY = {
  tenantId: 'tenant-1',
  scope: 'TENANT',
  scopeKey: 'tenant-1',
  maxActiveRuns: 50,
  maxActiveStages: 200,
  weight: 1,
  version: 3,
  updatedBy: 'system',
  updatedAtEpochMillis: 1,
};
const calls: { url: string; method: string; body?: string | undefined }[] = [];
const report: Reporter = () => vi.fn();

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
      if (text === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
      if (text.startsWith('/api/v1/pipeline-admin/queue?'))
        return json({ records: [QUEUE_ITEM], total: 1, size: 10, current: 1, pages: 1 });
      if (text.startsWith('/api/v1/pipeline-admin/limits?'))
        return json({ records: [POLICY], total: 1, size: 10, current: 1, pages: 1 });
      if (text === '/api/v1/platform/tenants') return json([]);
      if (text.includes('/pipeline-admin/queue/queue-1/admit'))
        return json({ ...QUEUE_ITEM, state: 'ADMITTED' });
      if (text === '/api/v1/pipeline-admin/limits')
        return json({ ...POLICY, maxActiveRuns: 20, version: 4 });
      return json(QUEUE_ITEM);
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  document.querySelectorAll('.ant-modal-root, .ant-select-dropdown').forEach((el) => {
    el.remove();
  });
  vi.restoreAllMocks();
});

function renderWithPermissions(node: ReactNode, canManageQuota = true) {
  const permissions: PermissionView = {
    ...PERMISSIVE,
    actions: canManageQuota
      ? PERMISSIVE.actions
      : PERMISSIVE.actions.filter((action) => action !== 'MANAGE_PIPELINE_QUOTA'),
    platformAdmin: canManageQuota,
  };
  return render(
    <PermissionProvider tenant="t-1" loader={async () => permissions}>
      <FailureReporterProvider report={report}>{node}</FailureReporterProvider>
    </PermissionProvider>,
  );
}

describe('pipeline admission administration', () => {
  it('lists the queue and manually admits an item with an audit reason', async () => {
    renderWithPermissions(<PipelineAdmission onBack={vi.fn()} />);
    expect(await screen.findByText('deploy-prod')).toBeTruthy();
    await userEvent.click(screen.getByRole('button', { name: /人工放行/ }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(
      dialog.querySelector('textarea[aria-label="操作原因"]') as HTMLTextAreaElement,
      {
        target: { value: 'approved for release' },
      },
    );
    await userEvent.click(
      dialog.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLElement,
    );
    await waitFor(() =>
      expect(
        calls.some(
          (call) =>
            call.url === '/api/v1/pipeline-admin/queue/queue-1/admit' &&
            call.method === 'POST' &&
            call.body === '{"reason":"approved for release"}',
        ),
      ).toBe(true),
    );
  });

  it('edits a quota policy with optimistic versioning', async () => {
    renderWithPermissions(<PipelineAdmission onBack={vi.fn()} />);
    await userEvent.click(await screen.findByRole('button', { name: '编辑配额' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(dialog.querySelector('input[aria-label="活跃运行上限"]') as HTMLInputElement, {
      target: { value: '20' },
    });
    await userEvent.click(
      dialog.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLElement,
    );
    await waitFor(() =>
      expect(
        calls.some(
          (call) =>
            call.url === '/api/v1/pipeline-admin/limits' &&
            call.method === 'PUT' &&
            JSON.parse(call.body ?? '{}').expectedVersion === 3 &&
            JSON.parse(call.body ?? '{}').maxActiveRuns === 20,
        ),
      ).toBe(true),
    );
  });

  it('fails closed for a caller without the quota action', async () => {
    renderWithPermissions(<PipelineAdmission onBack={vi.fn()} />, false);
    expect(await screen.findByText('仅平台管理员可管理全局准入队列与配额')).toBeTruthy();
    expect(calls.some((call) => call.url.includes('/api/v1/pipeline-admin/'))).toBe(false);
  });

  it('keeps a failed queue read in its panel and re-reads on retry', async () => {
    let fail = true;
    let queueReads = 0;
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string | URL) => {
        const text = String(url);
        if (text === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
        if (text.startsWith('/api/v1/pipeline-admin/queue?')) {
          queueReads += 1;
          if (fail) {
            return json({ error: 'control plane down', code: 'INTERNAL_ERROR' }, 500);
          }
          return json({ records: [QUEUE_ITEM], total: 1, size: 10, current: 1, pages: 1 });
        }
        if (text.startsWith('/api/v1/pipeline-admin/limits?')) {
          return json({ records: [POLICY], total: 1, size: 10, current: 1, pages: 1 });
        }
        if (text === '/api/v1/platform/tenants') return json([]);
        return json(QUEUE_ITEM);
      }),
    );

    renderWithPermissions(<PipelineAdmission onBack={vi.fn()} />);

    expect(await screen.findByText('control plane down')).toBeTruthy();
    fail = false;
    const before = queueReads;
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByText('deploy-prod')).toBeTruthy();
    expect(queueReads).toBeGreaterThan(before);
  });
});
