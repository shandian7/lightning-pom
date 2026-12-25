// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, type Mock, vi } from 'vitest';
import type { Failure } from '../api/api';
import type { Reporter } from '../components/FailureAlert';
import { FailureReporterProvider } from '../components/FailureReporter';
import { TenantVariablesCard } from './organization/TenantVariablesCard';

/**
 * Two promises this card has to keep: the table never renders a value, and a save is a PUT under the name (so
 * re-declaring replaces rather than creating a second row).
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

function page(records: object[]) {
  return {
    records,
    total: records.length,
    size: 20,
    current: 1,
    pages: records.length === 0 ? 0 : 1,
  };
}

const ROWS = [
  {
    key: 'API_TOKEN',
    secret: true,
    updatedAtEpochMillis: Date.parse('2026-11-18T13:00:00Z'),
    updatedBy: 'u-1',
    updatedByName: 'Ann Admin',
  },
  {
    key: 'DB_HOST',
    secret: false,
    updatedAtEpochMillis: Date.parse('2026-11-18T12:00:00Z'),
    updatedBy: 'u-1',
    updatedByName: 'Ann Admin',
  },
];

describe('the tenant variable card', () => {
  it('lists names and types without any value', async () => {
    handler = async (url) => {
      if (url.startsWith('/api/v1/tenant-variables')) {
        return answered(200, page(ROWS));
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <TenantVariablesCard />
      </FailureReporterProvider>,
    );

    await waitFor(() => expect(screen.getByText('API_TOKEN')).toBeTruthy());
    expect(screen.getByText('密钥')).toBeTruthy();
    expect(screen.getByText('明文')).toBeTruthy();
    expect(document.body.textContent).not.toContain('plain-token');
  });

  it('saves under the name with a PUT', async () => {
    const calls: string[] = [];
    handler = async (url, init) => {
      calls.push(`${init?.method ?? 'GET'} ${url}`);
      if (init?.method === 'PUT') {
        return answered(200, {
          key: 'DB_HOST',
          secret: false,
          updatedAtEpochMillis: Date.parse('2026-11-18T13:00:00Z'),
          updatedBy: 'u-1',
          updatedByName: 'Ann Admin',
        });
      }
      return answered(200, page([]));
    };
    const { report } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <TenantVariablesCard />
      </FailureReporterProvider>,
    );
    await waitFor(() => expect(screen.getByLabelText('变量名')).toBeTruthy());
    await user.type(screen.getByLabelText('变量名'), 'DB_HOST');
    await user.type(screen.getByLabelText('值'), 'db.internal');
    await user.click(screen.getByRole('button', { name: /保\s*存/ }));

    await waitFor(() => expect(calls).toContain('PUT /api/v1/tenant-variables/DB_HOST'));
  });

  it('keeps a refused read beside the table and re-reads it on retry', async () => {
    let reads = 0;
    handler = async (url) => {
      if (url.startsWith('/api/v1/tenant-variables')) {
        reads += 1;
        return reads === 1
          ? answered(403, { error: 'principal may not READ_VARIABLES', code: 'FORBIDDEN' })
          : answered(200, page(ROWS));
      }
      return answered(404, {});
    };
    const { report, slots } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <TenantVariablesCard />
      </FailureReporterProvider>,
    );

    await screen.findByText('FORBIDDEN');
    expect(slots.get('tenant-variables')?.mock.calls.at(-1)?.[0]).toBeNull();

    await user.click(screen.getByRole('button', { name: /重\s*试/ }));

    await screen.findByText('API_TOKEN');
    expect(reads).toBe(2);
    expect(screen.queryByText('FORBIDDEN')).toBeNull();
  });

  it('keeps a write refusal in the shell slot', async () => {
    handler = async (url, init) => {
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (init?.method === 'PUT') {
        return answered(403, { error: 'principal may not WRITE_VARIABLES', code: 'FORBIDDEN' });
      }
      return answered(200, page([]));
    };
    const { report, slots } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <TenantVariablesCard />
      </FailureReporterProvider>,
    );
    await waitFor(() => expect(screen.getByLabelText('变量名')).toBeTruthy());
    await user.type(screen.getByLabelText('变量名'), 'DB_HOST');
    await user.type(screen.getByLabelText('值'), 'db.internal');
    await user.click(screen.getByRole('button', { name: /保\s*存/ }));

    await waitFor(() =>
      expect(slots.get('tenant-variable-write')?.mock.calls.at(-1)?.[0]).toMatchObject({
        code: 'FORBIDDEN',
      }),
    );
  });

  it('deletes through the confirm and reloads the list', async () => {
    const calls: string[] = [];
    handler = async (url, init) => {
      calls.push(`${init?.method ?? 'GET'} ${url}`);
      if (init?.method === 'DELETE') {
        return answered(200, { key: 'DB_HOST', removed: true });
      }
      return answered(200, page(ROWS));
    };
    const { report } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <TenantVariablesCard />
      </FailureReporterProvider>,
    );
    await waitFor(() => expect(screen.getByText('DB_HOST')).toBeTruthy());
    const deletes = screen.getAllByRole('button', { name: /删\s*除/ });
    await user.click(deletes[deletes.length - 1] as HTMLElement);
    await waitFor(() => expect(document.querySelector('.ant-popconfirm-buttons')).not.toBeNull());
    const confirm = document.querySelector<HTMLButtonElement>(
      '.ant-popconfirm-buttons .ant-btn-primary',
    );
    expect(confirm).not.toBeNull();
    await user.click(confirm as HTMLButtonElement);

    await waitFor(() => expect(calls).toContain('DELETE /api/v1/tenant-variables/DB_HOST'));
  });
});
