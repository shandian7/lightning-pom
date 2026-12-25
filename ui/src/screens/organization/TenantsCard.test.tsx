// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { TenantsCard } from './TenantsCard';

const listOwnTenants = vi.fn(async () => ({
  records: [
    {
      tenant: 't-1',
      displayName: '运营租户',
      roles: ['OWNER'],
      current: true,
      status: 'ACTIVE' as const,
    },
    {
      tenant: 't-2',
      displayName: null,
      roles: ['MEMBER'],
      current: false,
      status: 'SUSPENDED' as const,
    },
  ],
  total: 2,
  size: 10,
  current: 1,
  pages: 1,
}));

vi.mock('../../api/api', async (importOriginal) => {
  const original = await importOriginal<typeof import('../../api/api')>();
  return { ...original, listOwnTenants: () => listOwnTenants() };
});

function reporter(): Reporter {
  return () => vi.fn();
}

afterEach(() => {
  cleanup();
  listOwnTenants.mockClear();
});

describe('the own-tenants card', () => {
  it('shows the tenant id, the current marker and the suspended marker', async () => {
    render(
      <FailureReporterProvider report={reporter()}>
        <TenantsCard />
      </FailureReporterProvider>,
    );

    expect(await screen.findByText('运营租户')).toBeTruthy();
    expect(screen.getByText('当前')).toBeTruthy();
    expect(screen.getByText('已停用')).toBeTruthy();
    expect(screen.getByText(/未命名/)).toBeTruthy();
    expect(screen.getAllByText('t-1').length).toBeGreaterThan(0);
    expect(listOwnTenants).toHaveBeenCalled();
  });

  it('keeps a refused read beside the table and re-reads it on retry', async () => {
    listOwnTenants.mockImplementationOnce(
      async () =>
        ({
          kind: 'forbidden',
          code: 'FORBIDDEN',
          message: { text: 'principal may not READ_TENANTS' },
        }) as never,
    );
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={reporter()}>
        <TenantsCard />
      </FailureReporterProvider>,
    );

    await screen.findByText('FORBIDDEN');
    await user.click(screen.getByRole('button', { name: /重\s*试/ }));

    await screen.findByText('运营租户');
    expect(listOwnTenants).toHaveBeenCalledTimes(2);
    expect(screen.queryByText('FORBIDDEN')).toBeNull();
  });
});
