import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ReactNode } from 'react';
import type { PermissionView } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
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
const calls: { url: string; method: string; body?: string }[] = [];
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

function renderWithPermissions(node: ReactNode) {
  const permissions: PermissionView = { ...PERMISSIVE, actions: PERMISSIVE.actions };
  return render(
    <PermissionProvider tenant="t-1" loader={async () => permissions}>
      {node}
    </PermissionProvider>,
  );
}

describe('pipeline template shares', () => {
  it('creates an owner-side share', async () => {
    renderWithPermissions(
      <ShareTemplateModal template={TEMPLATE} onClose={vi.fn()} onDone={vi.fn()} report={report} />,
    );
    const dialog = await screen.findByRole('dialog');
    // The tester is a platform administrator, so the grantee is picked from the cross-tenant directory.
    const grantee = dialog.querySelector('[aria-label="接收租户 ID"]') as HTMLElement;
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
    renderWithPermissions(<PipelineTemplateShares report={report} />);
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
    renderWithPermissions(<PipelineTemplateShares report={report} />);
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

    renderWithPermissions(<PipelineTemplateShares report={report} />);

    expect(await screen.findByText('control plane down')).toBeTruthy();
    fail = false;
    const before = reads;
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByText('待批准')).toBeTruthy();
    expect(reads).toBeGreaterThan(before);
  });
});
