// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ReactNode } from 'react';
import type { PermissionView } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { PermissionProvider } from '../../permissions/PermissionProvider';
import { PERMISSIVE } from '../../test/permissions';
import { PipelineTemplateShares, ShareTemplateModal } from './PipelineTemplateShares';

const TEMPLATE = {
  id: 'template-1',
  name: 'release-template',
  description: '',
  templateVersion: 1,
  formatVersion: 1,
  maxParallelStages: 8,
  updatedAtEpochMillis: 1,
};
const SHARE = {
  id: 'share-1',
  tenantId: 'tenant-owner',
  templateId: TEMPLATE.id,
  granteeTenantId: 'tenant-recipient',
  scopes: ['READ'],
  enabled: true,
  approved: false,
  expiresAtEpochMillis: null,
  createdAtEpochMillis: 1,
  updatedAtEpochMillis: 1,
};
const calls: { url: string; method: string; body?: string | undefined }[] = [];
let approvedByDefault = false;
const report: Reporter = () => vi.fn();

/** Approve and revoke ask first; this reaches the newest open confirmation's own button. */
async function confirmPopconfirm(name: RegExp): Promise<void> {
  const pop = await waitFor(() => {
    const all = document.querySelectorAll<HTMLElement>('.ant-popconfirm');
    expect(all.length).toBeGreaterThan(0);
    return all[all.length - 1] as HTMLElement;
  });
  fireEvent.click(within(pop).getByRole('button', { name }));
}

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

beforeEach(() => {
  calls.length = 0;
  approvedByDefault = false;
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
      if (text === '/api/v1/platform/tenants')
        return json([{ tenantId: 'tenant-recipient', displayName: 'Recipient', status: 'ACTIVE' }]);
      if (text === '/api/v1/cross-tenant-invites' && init?.method === 'POST') {
        const body = JSON.parse((init?.body as string) ?? '{}') as { inviteType?: string };
        return json(
          {
            id: 'invite-1',
            token: body.inviteType === 'GRANT' ? 'pgi_demo' : 'tsi_demo',
            expiresAtEpochMillis: 4102444800000,
          },
          201,
        );
      }
      if (text === '/api/v1/cross-tenant-invites/preview' && init?.method === 'POST') {
        const body = JSON.parse((init?.body as string) ?? '{}') as { token?: string };
        const grant = body.token === 'pgi_demo';
        return json({
          inviteType: grant ? 'GRANT' : 'TEMPLATE_SHARE',
          issuerTenantName: grant ? 'Beta Corp' : 'Acme',
          remoteResourceName: grant ? 'pipe-b' : 'release-template',
          remoteSide: grant ? 'UPSTREAM' : null,
          expiresAtEpochMillis: 4102444800000,
        });
      }
      if (text === '/api/v1/cross-tenant-invites/redeem' && init?.method === 'POST') {
        const body = JSON.parse((init?.body as string) ?? '{}') as { token?: string };
        const grant = body.token === 'pgi_demo';
        return json({
          kind: grant ? 'GRANT' : 'TEMPLATE_SHARE',
          grantId: grant ? 'grant-9' : null,
          shareId: grant ? null : 'share-9',
          counterpartyTenantId: 'tenant-x',
          counterpartyTenantName: grant ? 'Beta Corp' : 'Acme',
        });
      }
      if (text.startsWith('/api/v1/pipeline-template-shares?')) {
        const approved = text.includes('direction=OUTBOUND');
        return json({
          records: [{ ...SHARE, approved: approvedByDefault || approved }],
          total: 1,
          size: 10,
          current: 1,
          pages: 1,
        });
      }
      if (text.includes('/pipeline-template-shares/share-1/')) {
        return json({ ...SHARE, approved: true });
      }
      if (text === '/api/v1/pipeline-templates/template-1/shares') return json(SHARE, 201);
      return json(SHARE);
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

function renderWithPermissions(node: ReactNode, platformAdmin = true) {
  const permissions: PermissionView = {
    ...PERMISSIVE,
    platformAdmin,
    actions: PERMISSIVE.actions,
  };
  return render(
    <PermissionProvider tenant="t-1" loader={async () => permissions}>
      <FailureReporterProvider report={report}>{node}</FailureReporterProvider>
    </PermissionProvider>,
  );
}

describe('pipeline template shares', () => {
  it('creates an owner-side share', async () => {
    renderWithPermissions(
      <ShareTemplateModal template={TEMPLATE} onClose={vi.fn()} onDone={vi.fn()} />,
    );
    const dialog = await screen.findByRole('dialog');
    // The tester is a platform administrator, so the grantee is picked from the cross-tenant directory.
    const grantee = dialog.querySelector('[aria-label="接收租户"]') as HTMLElement;
    await userEvent.click(grantee);
    await userEvent.click(await screen.findByRole('option', { name: /Recipient/ }));
    await userEvent.click(
      dialog.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLElement,
    );
    await waitFor(() =>
      expect(
        calls.some(
          (call) =>
            call.url === '/api/v1/pipeline-templates/template-1/shares' && call.method === 'POST',
        ),
      ).toBe(true),
    );
  });

  it('approves an incoming share', async () => {
    renderWithPermissions(<PipelineTemplateShares />);
    expect(await screen.findByText('待批准')).toBeTruthy();
    await userEvent.click(screen.getByRole('button', { name: /批\s*准/ }));
    await confirmPopconfirm(/批\s*准/);
    await waitFor(() =>
      expect(
        calls.some((call) => call.url.endsWith('/pipeline-template-shares/share-1/approve')),
      ).toBe(true),
    );
  });

  it('revokes an outgoing approved share', async () => {
    approvedByDefault = true;
    renderWithPermissions(<PipelineTemplateShares />);
    await userEvent.click(await screen.findByText('发出'));
    expect(await screen.findByText('已批准')).toBeTruthy();
    await userEvent.click(screen.getByRole('button', { name: /撤\s*销/ }));
    await confirmPopconfirm(/撤\s*销/);
    await waitFor(() =>
      expect(
        calls.some((call) => call.url.endsWith('/pipeline-template-shares/share-1/revoke')),
      ).toBe(true),
    );
  });

  it('mints a one-time share invite for a normal owner', async () => {
    renderWithPermissions(
      <ShareTemplateModal template={TEMPLATE} onClose={vi.fn()} onDone={vi.fn()} />,
      false,
    );
    const dialog = await screen.findByRole('dialog');
    expect(dialog.textContent).toContain('生成分享邀请');
    fireEvent.click(dialog.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLElement);

    expect(await screen.findByText('tsi_demo')).toBeTruthy();
    // The reveal warns twice over - modal title and alert title - both say the code is one-time.
    expect(screen.getAllByText('邀请码只显示一次').length).toBeGreaterThan(0);
    await waitFor(() => {
      const post = calls.find(
        (call) => call.url === '/api/v1/cross-tenant-invites' && call.method === 'POST',
      );
      expect(post?.body).toContain('"inviteType":"TEMPLATE_SHARE"');
      expect(post?.body).toContain('"resourceId":"template-1"');
      expect(post?.body).toContain('"maxUses":1');
    });
  });

  it('accepts a share invite by pasting its code', async () => {
    renderWithPermissions(<PipelineTemplateShares />, false);
    fireEvent.click(await screen.findByRole('button', { name: '通过邀请码接收' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(dialog.querySelector('#share-invite-token') as HTMLInputElement, {
      target: { value: 'tsi_demo' },
    });
    fireEvent.click(within(dialog).getByRole('button', { name: /预\s*览/ }));

    expect(await within(dialog).findByText(/Acme/)).toBeTruthy();
    const ok = dialog.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLButtonElement;
    await waitFor(() => expect(ok.disabled).toBe(false));
    fireEvent.click(ok);

    await waitFor(() => {
      const post = calls.find(
        (call) => call.url === '/api/v1/cross-tenant-invites/redeem' && call.method === 'POST',
      );
      expect(post?.body).toContain('"token":"tsi_demo"');
    });
    expect(await within(dialog).findByText('已接收模板共享，等待模板属主批准。')).toBeTruthy();
  });

  it('keeps an unreadable share invite code in the dialog', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string | URL, init?: RequestInit) => {
        const text = String(url);
        if (text === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
        if (text === '/api/v1/cross-tenant-invites/preview' && init?.method === 'POST') {
          return json({ error: 'unknown token', code: 'INVALID_REQUEST' }, 400);
        }
        if (text.startsWith('/api/v1/pipeline-template-shares?')) {
          return json({ records: [], total: 0, size: 10, current: 1, pages: 0 });
        }
        return json(SHARE);
      }),
    );
    renderWithPermissions(<PipelineTemplateShares />, false);
    fireEvent.click(await screen.findByRole('button', { name: '通过邀请码接收' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(dialog.querySelector('#share-invite-token') as HTMLInputElement, {
      target: { value: 'tsi_gone' },
    });
    fireEvent.click(within(dialog).getByRole('button', { name: /预\s*览/ }));

    expect(
      await within(dialog).findByText('这个请求这个平台服务不了，字段与取值先对一遍'),
    ).toBeTruthy();
    expect(screen.getByRole('dialog')).toBeTruthy();
  });

  it('keeps a failed share read in the panel and re-reads on retry', async () => {
    let fail = true;
    let reads = 0;
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string | URL) => {
        const text = String(url);
        if (text === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
        if (text.startsWith('/api/v1/pipeline-template-shares?')) {
          reads += 1;
          if (fail) {
            return json({ error: 'control plane down', code: 'INTERNAL_ERROR' }, 500);
          }
          return json({ records: [SHARE], total: 1, size: 10, current: 1, pages: 1 });
        }
        return json(SHARE);
      }),
    );

    renderWithPermissions(<PipelineTemplateShares />);

    expect(await screen.findByText('control plane down')).toBeTruthy();
    fail = false;
    const before = reads;
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByText('待批准')).toBeTruthy();
    expect(reads).toBeGreaterThan(before);
  });
});
