// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Failure } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { UpgradePanel } from './UpgradePanel';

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

const UPGRADE = {
  id: 'up-1',
  agentId: 'agent-1',
  packageName: 'lightningpom-agent',
  fromVersion: '1.0.0',
  toVersion: '1.1.0',
  status: 'SUCCEEDED',
  detail: 'done',
  createdAtEpochMillis: Date.parse('2026-11-18T00:00:00Z'),
  updatedAtEpochMillis: Date.parse('2026-11-18T00:01:00Z'),
};

function answered(status: number, body: unknown): Response {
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
  const slot = vi.fn<(answer: Failure | null) => void>();
  const report: Reporter = () => slot;
  return { report, slot };
}

describe('the upgrade ledger', () => {
  it('keeps a refused read on the panel and re-reads on retry', async () => {
    let reads = 0;
    handler = async (url) => {
      if (url.includes('/upgrades?limit=30')) {
        reads += 1;
        return reads === 1
          ? answered(503, { error: 'boom', code: 'INTERNAL_ERROR' })
          : answered(200, [UPGRADE]);
      }
      return answered(404, {});
    };
    const { report, slot } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <UpgradePanel agent={AGENT} />
      </FailureReporterProvider>,
    );

    await waitFor(() => expect(document.querySelector('.lp-inline-failures')).not.toBeNull());
    expect(slot.mock.calls.some(([answer]) => answer !== null)).toBe(false);

    await userEvent.setup().click(screen.getByRole('button', { name: /重\s*试/ }));

    expect(await screen.findByText('1.1.0')).toBeTruthy();
    expect(reads).toBeGreaterThan(1);
    expect(document.querySelector('.lp-inline-failures')).toBeNull();
  });
});
