import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Reporter } from '../../components/FailureAlert';
import {
  listMyCrossTenantInvites,
  revokeCrossTenantInvite,
  type IssuedInviteView,
} from '../../api/crossTenantInvites';
import { IssuedInvitesCard } from './IssuedInvitesCard';

afterEach(cleanup);

const INVITE = {
  id: 'invite-1',
  inviteType: 'GRANT' as const,
  offeredSide: 'UPSTREAM' as const,
  state: 'PENDING' as const,
  maxUses: 1,
  usedCount: 0,
  expiresAtEpochMillis: Date.parse('2027-01-06T10:00:00Z'),
  createdAtEpochMillis: Date.parse('2026-12-06T10:00:00Z'),
};

function harness(options: { records?: IssuedInviteView[]; failMine?: boolean } = {}) {
  const calls: Array<{ url: string; method: string; body?: unknown }> = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string | URL, init?: RequestInit) => {
      const text = String(url);
      calls.push({
        url: text,
        method: init?.method ?? 'GET',
        body: init?.body === undefined ? undefined : JSON.parse(String(init.body)),
      });
      if (text === '/api/v1/csrf') {
        return json({ token: 'csrf', headerName: 'X-CSRF' }, 200);
      }
      if (text.startsWith('/api/v1/cross-tenant-invites/mine')) {
        if (options.failMine) {
          return json({ code: 'INVITE_RATE_LIMITED' }, 429);
        }
        const records = options.records ?? [INVITE];
        return json({ records, total: records.length, current: 1, size: 20, pages: 1 }, 200);
      }
      if (/\/cross-tenant-invites\/[^/]+\/revoke$/.test(text)) {
        return new Response(null, { status: 204 });
      }
      throw new Error(`unrouted fetch: ${text}`);
    }),
  );
  const report: Reporter = () => vi.fn();
  render(<IssuedInvitesCard report={report} />);
  return calls;
}

void listMyCrossTenantInvites;
void revokeCrossTenantInvite;

describe('the issuer roster', () => {
  it('lists what is still waiting and retires a code that was never used', async () => {
    const calls = harness();

    expect(await screen.findByText('跨租户授权')).toBeTruthy();
    expect(screen.getByText('待使用')).toBeTruthy();
    expect(screen.getByText('上游')).toBeTruthy();
    expect(screen.getByText('0 / 1')).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: /撤\s*销/ }));
    const popover = await screen.findByText('撤销后对端将无法再用这个邀请码，确定撤销吗？');
    const panel = popover.closest('.ant-popover') as HTMLElement;
    fireEvent.click(within(panel).getByRole('button', { name: /撤\s*销/ }));

    await waitFor(() => {
      const revoke = calls.find((call) => call.method === 'POST' && call.url.includes('/revoke'));
      expect(revoke?.url).toContain('/api/v1/cross-tenant-invites/invite-1/revoke');
    });
  });

  it('says so plainly when nothing has been minted yet', async () => {
    harness({ records: [] });

    expect(await screen.findByText('还没有发出邀请码。')).toBeTruthy();
  });

  it('does not offer a withdrawal once the code is spent or withdrawn', async () => {
    harness({
      records: [
        { ...INVITE, id: 'spent', state: 'REDEEMED' },
        { ...INVITE, id: 'gone', state: 'REVOKED' },
      ],
    });

    expect(await screen.findByText('已使用')).toBeTruthy();
    expect(screen.queryByRole('button', { name: /撤\s*销/ })).toBeNull();
  });
});

function json(body: unknown, status: number): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}
