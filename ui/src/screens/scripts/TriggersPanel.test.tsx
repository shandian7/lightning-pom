// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, type Mock, vi } from 'vitest';
import type { Failure } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { GrantAll } from '../../test/permissions';
import { TriggersPanel } from './TriggersPanel';

/**
 * The trigger panel has to keep two promises: the list shows a prefix and never the token, and a revoked row
 * leaves the table without the screen pretending the door is still open.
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

const SCRIPT = {
  id: 's-1',
  name: 'deploy',
  description: '',
  body: 'echo hi',
  kind: 'SHELL' as const,
  defaultArgs: '',
  createdAtEpochMillis: Date.parse('2026-11-18T08:00:00Z'),
  createdBy: 'u-1',
  createdByName: 'Ann Admin',
  updatedAtEpochMillis: Date.parse('2026-11-18T09:00:00Z'),
  updatedBy: 'u-1',
  updatedByName: 'Ann Admin',
};

const TRIGGER = {
  id: 't-1',
  name: 'ci',
  tokenPrefix: 'st_abcdef',
  agentId: 'ag-1',
  variables: 1,
  minIntervalSeconds: 60,
  expiresAtEpochMillis: null,
  revokedAtEpochMillis: null,
  versionMatches: true,
  lastUsedAtEpochMillis: null,
  createdAtEpochMillis: Date.parse('2026-11-18T09:00:00Z'),
  createdBy: 'u-1',
  state: 'ACTIVE' as const,
};

function page(records: object[]) {
  return {
    records,
    total: records.length,
    size: 20,
    current: 1,
    pages: records.length === 0 ? 0 : 1,
  };
}

describe('the trigger panel', () => {
  it('shows the prefix and the state, never a token', async () => {
    handler = async (url) => {
      if (url.startsWith('/api/v1/scripts/s-1/triggers')) {
        return answered(200, page([TRIGGER]));
      }
      if (url.startsWith('/api/v1/agents')) {
        return answered(
          200,
          page([
            {
              id: 'ag-1',
              name: 'edge-1',
              publicKeyFingerprint: 'SHA-256:00key',
              agentVersion: '1.0.0',
              enrolledAtEpochMillis: Date.parse('2026-11-18T08:00:00Z'),
              lastSeenAtEpochMillis: Date.parse('2026-11-18T09:00:00Z'),
              revokedAtEpochMillis: null,
              versionMatches: true,
            },
          ]),
        );
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <TriggersPanel script={SCRIPT} />
      </FailureReporterProvider>,
    );

    await waitFor(() => expect(screen.getByText('ci')).toBeTruthy());
    expect(screen.getByText('st_abcdef…')).toBeTruthy();
    expect(screen.getByText('有效')).toBeTruthy();
    expect(screen.queryByText('st_abcdef', { exact: true })).toBeNull();
  });

  it('keeps a refused trigger list on the panel and retries it there', async () => {
    let reads = 0;
    handler = async (url) => {
      if (url.startsWith('/api/v1/scripts/s-1/triggers')) {
        reads += 1;
        return answered(403, { error: 'principal may not READ_SCRIPTS', code: 'FORBIDDEN' });
      }
      if (url.startsWith('/api/v1/agents')) {
        return answered(200, page([]));
      }
      return answered(404, {});
    };
    const { report, slots } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <TriggersPanel script={SCRIPT} />
      </FailureReporterProvider>,
    );

    await screen.findByText('没读到外部触发器');
    expect(screen.getByText('权限不足')).toBeTruthy();
    expect(slots.get('script-triggers')?.mock.calls.at(-1)?.[0]).toBeNull();

    const before = reads;
    await userEvent.setup().click(screen.getByRole('button', { name: /重\s*试/ }));
    await waitFor(() => expect(reads).toBeGreaterThan(before));
  });

  it('revokes a row through the confirm and reloads the list', async () => {
    let revoked = false;
    const calls: string[] = [];
    handler = async (url, init) => {
      calls.push(`${init?.method ?? 'GET'} ${url}`);
      if (url === '/api/v1/scripts/s-1/triggers/t-1' && init?.method === 'DELETE') {
        revoked = true;
        return answered(200, { id: 't-1', revoked: true });
      }
      if (url.startsWith('/api/v1/scripts/s-1/triggers')) {
        return answered(
          200,
          page(
            revoked
              ? [
                  {
                    ...TRIGGER,
                    state: 'REVOKED',
                    revokedAtEpochMillis: Date.parse('2026-11-18T10:00:00Z'),
                  },
                ]
              : [TRIGGER],
          ),
        );
      }
      return answered(200, page([]));
    };
    const { report } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <TriggersPanel script={SCRIPT} />
      </FailureReporterProvider>,
    );
    await waitFor(() => expect(screen.getByText('st_abcdef…')).toBeTruthy());
    await user.click(screen.getByRole('button', { name: /撤\s*销/ }));
    await waitFor(() => expect(document.querySelector('.ant-popconfirm-buttons')).not.toBeNull());
    const confirm = document.querySelector<HTMLButtonElement>(
      '.ant-popconfirm-buttons .ant-btn-primary',
    );
    expect(confirm).not.toBeNull();
    await user.click(confirm as HTMLButtonElement);

    await waitFor(() => expect(screen.getByText('已撤销')).toBeTruthy());
    expect(calls).toContain('DELETE /api/v1/scripts/s-1/triggers/t-1');
  });

  it('refuses a malformed variable line before any request is sent', async () => {
    const calls: string[] = [];
    handler = async (url, init) => {
      calls.push(`${init?.method ?? 'GET'} ${url}`);
      if (url.startsWith('/api/v1/scripts/s-1/triggers')) {
        return answered(200, page([]));
      }
      return answered(
        200,
        page([
          {
            id: 'ag-1',
            name: 'edge-1',
            publicKeyFingerprint: 'SHA-256:00key',
            agentVersion: '1.0.0',
            enrolledAtEpochMillis: Date.parse('2026-11-18T08:00:00Z'),
            lastSeenAtEpochMillis: Date.parse('2026-11-18T09:00:00Z'),
            revokedAtEpochMillis: null,
            versionMatches: true,
          },
        ]),
      );
    };
    const { report } = reporter();
    const user = userEvent.setup();

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <TriggersPanel script={SCRIPT} />
        </FailureReporterProvider>
      </GrantAll>,
    );
    await waitFor(() => expect(screen.getByRole('button', { name: /新建触发器/ })).toBeTruthy());
    await user.type(screen.getByLabelText('名称'), 'ci');
    await user.click(screen.getByLabelText('目标机器'));
    await user.click(await screen.findByText('edge-1'));
    await user.type(screen.getByLabelText('固定变量'), 'not a pair');
    await user.click(screen.getByRole('button', { name: /新建触发器/ }));

    await waitFor(() => expect(screen.getByText(/这一行不是 NAME=value/)).toBeTruthy());
    expect(calls.some((call) => call.startsWith('POST /api/v1/scripts/s-1/triggers'))).toBe(false);
  });
});
