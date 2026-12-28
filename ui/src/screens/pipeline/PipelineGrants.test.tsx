// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App as AntApp } from 'antd';
import userEvent from '@testing-library/user-event';
import type { ReactNode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { PermissionView } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { PermissionProvider } from '../../permissions/PermissionProvider';
import { PERMISSIVE } from '../../test/permissions';
import { AcceptGrantInviteModal, CreateGrantInviteModal, PipelineGrants } from './PipelineGrants';

const GRANT = {
  id: 'grant-1',
  tenantId: 'tenant-a',
  direction: 'INBOUND',
  counterpartyTenantId: 'tenant-b',
  upstreamDefinitionId: 'pipe-b',
  downstreamDefinitionId: 'pipe-a',
  scopes: ['TRIGGER'],
  enabled: true,
  approved: false,
  expiresAtEpochMillis: null,
  createdAtEpochMillis: 1,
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
      if (text.startsWith('/api/v1/pipeline-grants?') && (init?.method ?? 'GET') === 'GET') {
        return json({ records: [GRANT], total: 1, current: 1, size: 10, pages: 1 });
      }
      if (text.startsWith('/api/v1/cross-tenant-invites/mine?')) {
        return json({ records: [], total: 0, current: 1, size: 20, pages: 0 });
      }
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
        return json({
          inviteType: 'GRANT',
          issuerTenantName: 'Beta Corp',
          remoteResourceName: 'pipe-b',
          remoteSide: 'UPSTREAM',
          expiresAtEpochMillis: 4102444800000,
        });
      }
      if (text === '/api/v1/cross-tenant-invites/redeem' && init?.method === 'POST') {
        return json({
          kind: 'GRANT',
          grantId: 'grant-9',
          shareId: null,
          counterpartyTenantId: 'tenant-x',
          counterpartyTenantName: 'Beta Corp',
        });
      }
      if (text.startsWith('/api/v1/cross-tenant-invites/mine?')) {
        return json({ records: [], total: 0, current: 1, size: 20, pages: 0 });
      }
      if (text === '/api/v1/platform/tenants') {
        const tenants = [
          { tenantId: 'tenant-b', displayName: 'Tenant B', status: 'ACTIVE' },
          { tenantId: 'tenant-c', displayName: 'Tenant C', status: 'ACTIVE' },
        ];
        return init?.method === 'POST' ? json(GRANT, 201) : json(tenants);
      }
      if (text.startsWith('/api/v1/pipelines?')) {
        return json({
          records: [
            {
              id: 'pipe-a',
              name: 'pipe-a',
              enabled: true,
              definitionVersion: 3,
              formatVersion: 2,
              maxParallelStages: 8,
              graphEditorEnabled: true,
              lastRunStatus: null,
              activeRunId: null,
              lastRunAtEpochMillis: null,
            },
          ],
          total: 1,
          current: 1,
          size: 200,
          pages: 1,
        });
      }
      if (text === '/api/v1/pipeline-grants' && init?.method === 'POST') {
        return json({ ...GRANT, id: 'grant-created' }, 201);
      }
      if (text.endsWith('/pipeline-grants/grant-1/approve')) {
        return json({ ...GRANT, approved: true });
      }
      if (text.endsWith('/pipeline-grants/grant-1/revoke')) {
        return json({ ...GRANT, enabled: false });
      }
      return json(GRANT);
    }),
  );
});

afterEach(async () => {
  await act(async () => {
    await new Promise((resolve) => setTimeout(resolve, 0));
  });
  cleanup();
  vi.unstubAllGlobals();
  document.querySelectorAll('.ant-modal-root, .ant-select-dropdown').forEach((element) => {
    element.remove();
  });
  vi.restoreAllMocks();
});

function renderWithPermissions(
  node: ReactNode,
  actions = PERMISSIVE.actions,
  platformAdmin = true,
) {
  const permissions: PermissionView = { ...PERMISSIVE, actions, platformAdmin };
  return render(
    <AntApp>
      <PermissionProvider tenant="t-1" loader={async () => permissions}>
        <FailureReporterProvider report={report}>{node}</FailureReporterProvider>
      </PermissionProvider>
    </AntApp>,
  );
}

describe('pipeline grants', () => {
  it('lists the incoming mirror and approves it', async () => {
    renderWithPermissions(<PipelineGrants onBack={vi.fn()} />);

    expect(await screen.findByText('tenant-b')).toBeTruthy();
    expect(
      calls.some(
        (call) =>
          call.url.startsWith('/api/v1/pipeline-grants?') && call.url.includes('direction=INBOUND'),
      ),
    ).toBe(true);
    await userEvent.click(screen.getByRole('button', { name: /批\s*准/ }));
    await waitFor(() =>
      expect(calls.some((call) => call.url.endsWith('/pipeline-grants/grant-1/approve'))).toBe(
        true,
      ),
    );
  });

  it('creates a grant with the selected scopes and expiry', async () => {
    renderWithPermissions(<PipelineGrants onBack={vi.fn()} />);

    fireEvent.click(await screen.findByRole('button', { name: /新建授权/ }));
    const dialog = await screen.findByRole('dialog');
    const counterparty = dialog.querySelector('#grant-counterparty') as HTMLElement;
    await userEvent.click(counterparty);
    await userEvent.click(await screen.findByRole('option', { name: /Tenant B/ }));
    // INBOUND: the downstream side is this tenant's own pipeline, chosen by name; the upstream side
    // belongs to the counterparty and stays an id input.
    fireEvent.change(dialog.querySelector('#grant-upstream') as HTMLInputElement, {
      target: { value: 'pipe-b' },
    });
    const localSide = screen.getByRole('combobox', { name: /本租户定义/ });
    await userEvent.click(localSide);
    await userEvent.click(await screen.findByRole('option', { name: /pipe-a/ }));
    const ok = dialog.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLButtonElement;
    await waitFor(() => expect(ok.disabled).toBe(false));
    fireEvent.click(ok);

    await waitFor(() => {
      const post = calls.find(
        (call) => call.url === '/api/v1/pipeline-grants' && call.method === 'POST',
      );
      expect(post?.body).toContain('"counterpartyTenantId":"tenant-b"');
      expect(post?.body).toContain('"upstreamDefinitionId":"pipe-b"');
      expect(post?.body).toContain('"downstreamDefinitionId":"pipe-a"');
      expect(post?.body).toContain('"scopes":["TRIGGER"]');
    });
  });

  it('keeps a refused grant creation open with its entered definitions', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string | URL, init?: RequestInit) => {
        const text = String(url);
        if (text === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
        if (text === '/api/v1/pipeline-grants' && init?.method === 'POST') {
          return json({ error: 'not allowed', code: 'ROLE_ESCALATION' }, 403);
        }
        if (text.startsWith('/api/v1/pipeline-grants?')) {
          return json({ records: [GRANT], total: 1, current: 1, size: 10, pages: 1 });
        }
        if (text.startsWith('/api/v1/cross-tenant-invites/mine?')) {
          return json({ records: [], total: 0, current: 1, size: 20, pages: 0 });
        }
        if (text === '/api/v1/platform/tenants') {
          return json([{ tenantId: 'tenant-b', displayName: 'Tenant B', status: 'ACTIVE' }]);
        }
        if (text.startsWith('/api/v1/pipelines?')) {
          return json({
            records: [
              {
                id: 'pipe-a',
                name: 'pipe-a',
                enabled: true,
                definitionVersion: 3,
                formatVersion: 2,
                maxParallelStages: 8,
                graphEditorEnabled: true,
                lastRunStatus: null,
                activeRunId: null,
                lastRunAtEpochMillis: null,
              },
            ],
            total: 1,
            current: 1,
            size: 200,
            pages: 1,
          });
        }
        return json(GRANT);
      }),
    );
    renderWithPermissions(<PipelineGrants onBack={vi.fn()} />);
    fireEvent.click(await screen.findByRole('button', { name: /新建授权/ }));
    const dialog = await screen.findByRole('dialog');
    const counterparty = dialog.querySelector('#grant-counterparty') as HTMLElement;
    await userEvent.click(counterparty);
    await userEvent.click(await screen.findByRole('option', { name: /Tenant B/ }));
    fireEvent.change(dialog.querySelector('#grant-upstream') as HTMLInputElement, {
      target: { value: 'pipe-b' },
    });
    const localSide = screen.getByRole('combobox', { name: /本租户定义/ });
    await userEvent.click(localSide);
    await userEvent.click(await screen.findByRole('option', { name: /pipe-a/ }));
    const ok = dialog.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLButtonElement;
    await waitFor(() => expect(ok.disabled).toBe(false));
    fireEvent.click(ok);

    expect(
      await within(dialog).findByText('这个角色会把成员带到当前租户权限之外，不能保存'),
    ).toBeTruthy();
    expect(dialog.textContent).toContain('Tenant B');
    expect((dialog.querySelector('#grant-upstream') as HTMLInputElement).value).toBe('pipe-b');
    expect(screen.getByRole('dialog')).toBeTruthy();
  });

  it('asks before discarding a partially entered grant', async () => {
    renderWithPermissions(<PipelineGrants onBack={vi.fn()} />);
    fireEvent.click(await screen.findByRole('button', { name: /新建授权/ }));
    const dialog = await screen.findByRole('dialog');
    const counterparty = dialog.querySelector('#grant-counterparty') as HTMLElement;
    await userEvent.click(counterparty);
    await userEvent.click(await screen.findByRole('option', { name: /Tenant B/ }));
    fireEvent.click(
      dialog.querySelector('.ant-modal-footer .ant-btn:not(.ant-btn-primary)') as HTMLElement,
    );

    expect((await screen.findAllByText('这份编辑还没有保存')).length).toBeGreaterThan(0);
    fireEvent.click(await screen.findByRole('button', { name: '再想想' }));
    expect(dialog.textContent).toContain('Tenant B');
  });

  it('mints a grant invite for a normal owner', async () => {
    renderWithPermissions(
      <CreateGrantInviteModal onClose={vi.fn()} onDone={vi.fn()} />,
      PERMISSIVE.actions,
      false,
    );
    const dialog = await screen.findByRole('dialog');
    const picker = within(dialog).getByRole('combobox', { name: '本租户定义' });
    fireEvent.mouseDown(picker.closest('.ant-select-selector') ?? picker);
    fireEvent.click(await screen.findByText(/pipe-a/));
    const ok = dialog.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLButtonElement;
    await waitFor(() => expect(ok.disabled).toBe(false));
    fireEvent.click(ok);

    await waitFor(() => {
      const post = calls.find(
        (call) => call.url === '/api/v1/cross-tenant-invites' && call.method === 'POST',
      );
      expect(post?.body).toContain('"inviteType":"GRANT"');
      expect(post?.body).toContain('"resourceId":"pipe-a"');
      expect(post?.body).toContain('"offeredSide":"UPSTREAM"');
    });
    expect(await screen.findByText('pgi_demo')).toBeTruthy();
    expect(screen.getAllByText('邀请码只显示一次').length).toBeGreaterThan(0);
  });

  it("accepts a grant invite with this tenant's matching definition", async () => {
    renderWithPermissions(
      <AcceptGrantInviteModal onClose={vi.fn()} onDone={vi.fn()} />,
      PERMISSIVE.actions,
      false,
    );
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(dialog.querySelector('#grant-invite-token') as HTMLInputElement, {
      target: { value: 'pgi_demo' },
    });
    fireEvent.click(within(dialog).getByRole('button', { name: /预\s*览/ }));
    expect(await within(dialog).findByText(/Beta Corp/)).toBeTruthy();

    // The issuer offered UPSTREAM, so ours is the downstream side.
    const local = await within(dialog).findByRole('combobox', { name: '本租户下游定义' });
    fireEvent.mouseDown(local.closest('.ant-select-selector') ?? local);
    fireEvent.click(await screen.findByText(/pipe-a/));
    const ok = dialog.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLButtonElement;
    await waitFor(() => expect(ok.disabled).toBe(false));
    fireEvent.click(ok);

    await waitFor(() => {
      const post = calls.find(
        (call) => call.url === '/api/v1/cross-tenant-invites/redeem' && call.method === 'POST',
      );
      expect(post?.body).toContain('"token":"pgi_demo"');
      expect(post?.body).toContain('"localDefinitionId":"pipe-a"');
    });
    expect(await within(dialog).findByText('已接收授权，等待对端批准。')).toBeTruthy();
  });

  it('hides the create and decision controls without the grant action', async () => {
    renderWithPermissions(<PipelineGrants onBack={vi.fn()} />, []);

    expect(await screen.findByText('tenant-b')).toBeTruthy();
    expect(screen.queryByRole('button', { name: /新建授权/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /批\s*准/ })).toBeNull();
  });

  it('keeps a failed grant read in the panel and re-reads on retry', async () => {
    let fail = true;
    let reads = 0;
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string | URL, init?: RequestInit) => {
        const text = String(url);
        if (text === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
        if (text.startsWith('/api/v1/pipeline-grants?') && (init?.method ?? 'GET') === 'GET') {
          reads += 1;
          if (fail) {
            fail = false;
            return json({ error: 'control plane down', code: 'INTERNAL_ERROR' }, 500);
          }
          return json({ records: [GRANT], total: 1, current: 1, size: 10, pages: 1 });
        }
        if (text.startsWith('/api/v1/cross-tenant-invites/mine?')) {
          return json({ records: [], total: 0, current: 1, size: 20, pages: 0 });
        }
        if (text === '/api/v1/platform/tenants') return json([]);
        if (text.startsWith('/api/v1/pipelines?'))
          return json({ records: [], total: 0, current: 1, size: 200, pages: 0 });
        return json(GRANT);
      }),
    );

    renderWithPermissions(<PipelineGrants onBack={vi.fn()} />);

    expect(await screen.findByText('control plane down')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByText('tenant-b')).toBeTruthy();
    expect(reads).toBe(2);
  });
});
