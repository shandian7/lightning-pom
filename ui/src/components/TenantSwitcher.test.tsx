// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { App as AntApp } from 'antd';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Failure } from '../api/api';
import type { Reporter } from './FailureAlert';
import { FailureReporterProvider } from './FailureReporter';
import { TenantSwitcher } from './TenantSwitcher';

function answered(status: number, body: object): Response {
  return new Response(JSON.stringify(body), { status });
}

let handler: (url: string, init?: RequestInit) => Promise<Response>;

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

const TENANTS = {
  records: [
    { tenant: 't-1', displayName: null, roles: ['OWNER'], current: true, status: 'ACTIVE' },
    { tenant: 't-2', displayName: 'Second', roles: ['OPERATOR'], current: false, status: 'ACTIVE' },
  ],
  truncated: false,
};

describe('the global tenant switcher', () => {
  it('asks for confirmation, posts the move and hands control back to App', async () => {
    let switched = false;
    handler = async (url, init) => {
      if (url.startsWith('/api/v1/tenants?')) {
        return answered(200, TENANTS);
      }
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/tenants/select') {
        switched = init?.method === 'POST';
        return answered(200, { tenant: 't-2', roles: ['OPERATOR'], current: true });
      }
      return answered(404, {});
    };
    const onTenantChanged = vi.fn(async () => {});
    const { report, slots } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <AntApp>
          <TenantSwitcher tenant="t-1" compact={false} onTenantChanged={onTenantChanged} />
        </AntApp>
      </FailureReporterProvider>,
    );

    const select = await screen.findByRole('combobox');
    await user.click(select);
    await user.click(await screen.findByText('Second'));
    await user.click(await screen.findByRole('button', { name: '确认切换' }));

    await waitFor(() => expect(onTenantChanged).toHaveBeenCalledTimes(1));
    expect(switched).toBe(true);
    expect(slots.get('tenant-switcher-write')?.mock.calls.at(-1)?.[0]).toBeNull();
  });

  it('shows a suspended tenant but does not offer it as a switch target', async () => {
    handler = async (url) =>
      url.startsWith('/api/v1/tenants?')
        ? answered(200, {
            records: [
              {
                tenant: 't-1',
                displayName: null,
                roles: ['OWNER'],
                current: true,
                status: 'ACTIVE',
              },
              {
                tenant: 't-2',
                displayName: 'Suspended',
                roles: ['OPERATOR'],
                current: false,
                status: 'SUSPENDED',
              },
            ],
            truncated: false,
          })
        : answered(404, {});
    const { report } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <AntApp>
          <TenantSwitcher tenant="t-1" compact={false} onTenantChanged={vi.fn(async () => {})} />
        </AntApp>
      </FailureReporterProvider>,
    );

    await user.click(await screen.findByRole('combobox'));
    const suspended = await screen.findByText('Suspended');
    expect(
      suspended
        .closest('.ant-select-item-option')
        ?.classList.contains('ant-select-item-option-disabled'),
    ).toBe(true);
    await user.click(suspended);
    expect(screen.queryByText('切换租户？')).toBeNull();
  });
});
