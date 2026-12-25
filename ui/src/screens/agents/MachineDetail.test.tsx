// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Failure } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { MachineDetail } from './MachineDetail';

function answered(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status });
}

const AGENT = {
  id: 'ag-1',
  name: 'edge-1',
  publicKeyFingerprint: 'SHA-256:abc',
  agentVersion: '1.0.0',
  enrolledAtEpochMillis: Date.parse('2026-11-18T00:00:00Z'),
  lastSeenAtEpochMillis: Date.parse('2026-11-18T00:01:00Z'),
  revokedAtEpochMillis: null,
  versionMatches: true,
};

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

describe('a machine opened from a direct link', () => {
  /**
   * The roster walk is a read, so its refusal stays on the page. The retry re-walks the same roster rather
   * than waiting for a reload, and a session-level refusal would still escape to the shell.
   */
  it('keeps a refused read on the page and re-reads on retry', async () => {
    let reads = 0;
    let failing = true;
    handler = async (url) => {
      if (url === '/api/v1/agents' || url.startsWith('/api/v1/agents?')) {
        reads += 1;
        return failing
          ? answered(503, { error: 'boom', code: 'INTERNAL_ERROR' })
          : answered(200, { records: [AGENT], truncated: false });
      }
      return answered(404, {});
    };
    const { report, slot } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <MachineDetail
          agentId="ag-1"
          initialAgent={null}
          section="overview"
          onSection={() => {}}
          onBack={() => {}}
        />
      </FailureReporterProvider>,
    );

    expect(await screen.findByText('没读到这台机器')).toBeTruthy();
    expect(document.querySelector('.lp-inline-failures')).not.toBeNull();
    expect(slot.mock.calls.some(([answer]) => answer !== null)).toBe(false);

    const before = reads;
    failing = false;
    await userEvent.setup().click(screen.getByRole('button', { name: /重\s*试/ }));

    await waitFor(() => expect(screen.getAllByText('edge-1').length).toBeGreaterThan(0));
    expect(reads).toBeGreaterThan(before);
    expect(document.querySelector('.lp-inline-failures')).toBeNull();
  });

  it('hands a credentials refusal to the shell instead of the page', async () => {
    handler = async () => answered(401, { error: 'sign in', code: 'UNAUTHENTICATED' });
    const { report, slot } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <MachineDetail
          agentId="ag-1"
          initialAgent={null}
          section="overview"
          onSection={() => {}}
          onBack={() => {}}
        />
      </FailureReporterProvider>,
    );

    await waitFor(() =>
      expect(slot.mock.calls.some(([answer]) => answer?.kind === 'credentials')).toBe(true),
    );
    expect(document.querySelector('.lp-inline-failures')).toBeNull();
  });
});
