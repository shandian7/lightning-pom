// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Failure } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { GrantAll } from '../../test/permissions';
import { MachineCommands } from './MachineCommands';

const AGENT = {
  id: 'agent-1',
  name: 'edge-1',
  publicKeyFingerprint: 'SHA-256:abc',
  agentVersion: '1.0.0',
  enrolledAtEpochMillis: Date.parse('2026-11-18T00:00:00Z'),
  lastSeenAtEpochMillis: Date.parse('2026-11-18T00:01:00Z'),
  revokedAtEpochMillis: null,
  versionMatches: true,
};

const RUNNING = {
  observedAtEpochMillis: Date.parse('2026-11-18T00:01:00Z'),
  heartbeatIntervalMillis: 15_000,
  runningCommandsAdvertised: true,
  commands: [
    {
      commandId: 'cmd-1',
      agentId: 'agent-1',
      firstReportedAtEpochMillis: Date.parse('2026-11-18T00:00:30Z'),
      reportedAtEpochMillis: Date.parse('2026-11-18T00:01:00Z'),
    },
  ],
};

function answered(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status });
}

/** Abort asks first, with the reason beside the command it belongs to. */
async function confirmAbort(): Promise<void> {
  const pop = await waitFor(() => {
    const element = document.querySelector('.ant-popconfirm');
    expect(element).not.toBeNull();
    return element as HTMLElement;
  });
  fireEvent.click(within(pop).getByRole('button', { name: /中\s*止/ }));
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
  const slot = vi.fn<(answer: Failure | null) => void>();
  const report: Reporter = () => slot;
  return { report, slot };
}

describe('the running-command mirror', () => {
  it('keeps a refused read beside the table and re-reads on retry', async () => {
    let reads = 0;
    handler = async (url) => {
      if (url.endsWith('/commands?limit=50')) {
        reads += 1;
        return reads === 1
          ? answered(503, { error: 'boom', code: 'INTERNAL_ERROR' })
          : answered(200, RUNNING);
      }
      return answered(404, {});
    };
    const { report, slot } = reporter();

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <MachineCommands agent={AGENT} />
        </FailureReporterProvider>
      </GrantAll>,
    );

    await waitFor(() => expect(document.querySelector('.lp-inline-failures')).not.toBeNull());
    expect(slot.mock.calls.some(([answer]) => answer !== null)).toBe(false);

    await userEvent.setup().click(screen.getByRole('button', { name: /重\s*试/ }));

    expect(await screen.findByText(/cmd-1/)).toBeTruthy();
    expect(reads).toBeGreaterThan(1);
    expect(document.querySelector('.lp-inline-failures')).toBeNull();
  });

  it('still hands an abort refusal to the shell', async () => {
    handler = async (url, init) => {
      const method = init?.method ?? 'GET';
      if (url.endsWith('/commands?limit=50')) {
        return answered(200, RUNNING);
      }
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (method === 'POST' && url.includes('/commands/cmd-1/abort')) {
        return answered(409, { error: 'cannot abort', code: 'COMMAND_NOT_RUNNING' });
      }
      return answered(404, {});
    };
    const { report, slot } = reporter();

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <MachineCommands agent={AGENT} />
        </FailureReporterProvider>
      </GrantAll>,
    );

    await screen.findByText(/cmd-1/);
    await userEvent.setup().click(screen.getByRole('button', { name: /中\s*止/ }));
    await confirmAbort();

    await waitFor(() =>
      expect(slot.mock.calls.some(([answer]) => answer?.code === 'COMMAND_NOT_RUNNING')).toBe(true),
    );
    expect(document.querySelector('.lp-inline-failures')).toBeNull();
  });
});
