// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render as rtlRender, screen, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { GrantAll } from '../../test/permissions';

// Production wraps every screen in a PermissionProvider; the fallback fails closed, so a bare render
// supplies the whole surface here to let gated buttons appear (see src/test/permissions.tsx).
const render = (ui: ReactNode) => rtlRender(<GrantAll>{ui}</GrantAll>);
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ConstantServiceView, Failure, Page } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { ServiceCard } from './ServiceCard';

const AGENT = {
  id: 'agent-1',
  name: 'edge-1',
  publicKeyFingerprint: 'SHA-256:abc',
  agentVersion: '1.0.0',
  enrolledAtEpochMillis: Date.parse('2026-11-18T00:00:00Z'),
  lastSeenAtEpochMillis: Date.parse('2026-11-18T00:00:00Z'),
  revokedAtEpochMillis: null,
  versionMatches: true,
};

const SERVICE: ConstantServiceView = {
  id: 'service-1',
  agentId: 'agent-1',
  name: 'worker',
  runMode: 'FILE',
  mainClass: null,
  jvmArgs: null,
  args: null,
  command: 'sleep 60',
  scriptId: null,
  workingDirectory: '/tmp',
  hasEnvironment: false,
  restartPolicy: 'ON_FAILURE',
  autoStart: false,
  logMaxBytes: 10 * 1024 * 1024,
  logKeepFiles: 5,
  probeKind: 'NONE',
  probePort: null,
  probePath: null,
  probeIntervalSeconds: 30,
  probeFailureThreshold: 3,
  version: 3,
  createdBy: 'owner-1',
  createdAtEpochMillis: Date.parse('2026-11-18T00:00:00Z'),
  updatedBy: 'owner-1',
  updatedAtEpochMillis: Date.parse('2026-11-18T00:00:00Z'),
  runtime: {
    desiredState: 'RUNNING',
    actualState: 'RUNNING',
    pid: 42,
    exitCode: null,
    restartCount: 1,
    lastError: null,
    reportedAtEpochMillis: Date.parse('2026-11-18T00:01:00Z'),
    definitionVersion: 3,
    health: 'UNKNOWN',
    probeError: null,
  },
};

function page(records: ConstantServiceView[]): Page<ConstantServiceView> {
  return { records, total: records.length, size: 200, current: 1, pages: 1 };
}

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json', 'X-LightningPom-Truncated': 'false' },
  });
}

const calls: { url: string; method: string }[] = [];
let listRecords: ConstantServiceView[];

beforeEach(() => {
  listRecords = [SERVICE];
  calls.length = 0;
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: string | URL | Request, init?: RequestInit) => {
      const url = String(input);
      calls.push({ url, method: init?.method ?? 'GET' });
      if (url === '/api/v1/csrf') {
        return json({ token: 't1', headerName: 'X-CSRF' });
      }
      if (url.startsWith('/api/v1/services?')) {
        return json(page(listRecords));
      }
      if (url === '/api/v1/services/service-1/start') {
        return new Response(null, { status: 204 });
      }
      if (url.startsWith('/api/v1/services/service-1/logs?')) {
        return json({
          serviceId: 'service-1',
          text: 'line one\nline two\n',
          truncated: false,
          lines: 2,
        });
      }
      return json({ error: 'not found', code: 'NOT_FOUND' }, 404);
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

function reporter() {
  const slot = vi.fn<(answer: Failure | null) => void>();
  const report: Reporter = () => slot;
  return { report, slot };
}

describe('the machine service card', () => {
  it('lists the agent services and reloads after a start write', async () => {
    const { report } = reporter();
    render(
      <FailureReporterProvider report={report}>
        <ServiceCard agent={AGENT} />
      </FailureReporterProvider>,
    );

    expect(await screen.findByText('worker')).not.toBeNull();
    expect(screen.getAllByText('RUNNING').length).toBeGreaterThan(0);
    expect(calls.some((call) => call.url.startsWith('/api/v1/services?'))).toBe(true);

    await userEvent.click(screen.getByRole('button', { name: /启\s*动/ }));

    await waitFor(() =>
      expect(calls.some((call) => call.url === '/api/v1/services/service-1/start')).toBe(true),
    );
    await waitFor(() =>
      expect(
        calls.filter((call) => call.url.startsWith('/api/v1/services?')).length,
      ).toBeGreaterThan(1),
    );
  });

  it('shows the tailed output of one service', async () => {
    const { report } = reporter();
    render(
      <FailureReporterProvider report={report}>
        <ServiceCard agent={AGENT} />
      </FailureReporterProvider>,
    );
    await screen.findByText('worker');

    await userEvent.click(screen.getByRole('button', { name: /日\s*志/ }));

    expect(await screen.findByText(/line one/)).not.toBeNull();
    expect(screen.getByText('本次返回 2 行')).not.toBeNull();
  });

  it('keeps a refused list beside the table and re-reads on retry', async () => {
    let reads = 0;
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string | URL | Request, init?: RequestInit) => {
        const url = String(input);
        calls.push({ url, method: init?.method ?? 'GET' });
        if (url.startsWith('/api/v1/services?')) {
          reads += 1;
          return reads === 1
            ? json({ error: 'boom', code: 'INTERNAL_ERROR' }, 503)
            : json(page(listRecords));
        }
        return json({ error: 'not found', code: 'NOT_FOUND' }, 404);
      }),
    );
    const { report, slot } = reporter();
    render(
      <FailureReporterProvider report={report}>
        <ServiceCard agent={AGENT} />
      </FailureReporterProvider>,
    );

    await waitFor(() => expect(document.querySelector('.lp-inline-failures')).not.toBeNull());
    // A read-level refusal is not the shell's: only the cleared answer reaches the global slot.
    expect(slot.mock.calls.some(([answer]) => answer !== null)).toBe(false);

    await userEvent.click(screen.getByRole('button', { name: /重\s*试/ }));

    expect(await screen.findByText('worker')).not.toBeNull();
    expect(reads).toBeGreaterThan(1);
    expect(document.querySelector('.lp-inline-failures')).toBeNull();
  });
});
