// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Failure } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { MetricHistoryCard } from './MetricHistoryCard';

function answered(status: number, body: object): Response {
  return new Response(JSON.stringify(body), { status });
}

type Handler = (url: string, init?: RequestInit) => Promise<Response>;
let handler: Handler;

beforeEach(() => {
  handler = async () => answered(200, history([]));
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: RequestInit) => handler(url, init)),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const AGENT = {
  id: 'agent-1',
  name: 'web-01',
  publicKeyFingerprint: 'SHA-256:abc',
  agentVersion: '1.0',
  enrolledAtEpochMillis: Date.parse('2026-11-17T08:00:00Z'),
  lastSeenAtEpochMillis: Date.parse('2026-11-17T09:00:00Z'),
  revokedAtEpochMillis: null,
  versionMatches: true,
};

function history(points: object[]) {
  return {
    agentId: 'agent-1',
    step: '5m',
    fromEpochMillis: 0,
    toEpochMillis: 1,
    points,
  };
}

function reporter() {
  const slot = vi.fn<(answer: Failure | null) => void>();
  const report: Reporter = () => slot;
  return { report, slot };
}

const point = (at: number, cpu: number, memory: number | null, disk: number | null) => ({
  atEpochMillis: at,
  metrics: [
    { metric: 'CPU', avg: cpu, max: cpu, min: cpu, sampleCount: 1 },
    ...(memory === null
      ? []
      : [{ metric: 'MEMORY', avg: memory, max: memory, min: memory, sampleCount: 1 }]),
    ...(disk === null ? [] : [{ metric: 'DISK', avg: disk, max: disk, min: disk, sampleCount: 1 }]),
  ],
});

describe('the machine resource history', () => {
  it('asks for the selected window and draws the three curves', async () => {
    let requested = '';
    handler = async (url) => {
      requested = url;
      return answered(
        200,
        history([point(Date.now() - 60_000, 12.5, 55, 70), point(Date.now(), 20, 60, 80)]),
      );
    };
    const { report } = reporter();
    render(
      <FailureReporterProvider report={report}>
        <MetricHistoryCard agent={AGENT} />
      </FailureReporterProvider>,
    );

    expect(await screen.findByLabelText('CPU 历史曲线')).not.toBeNull();
    expect(screen.getByLabelText('内存 历史曲线')).not.toBeNull();
    expect(screen.getByLabelText('磁盘 历史曲线')).not.toBeNull();
    expect(requested).toContain('/api/v1/agents/agent-1/metrics/history');
    expect(requested).toContain('step=5m');
    const from = Number(new URL(requested, 'http://x').searchParams.get('from'));
    const to = Number(new URL(requested, 'http://x').searchParams.get('to'));
    expect(to - from).toBe(60 * 60 * 1000);
  });

  it('says a window has no samples instead of drawing a zero line', async () => {
    const { report } = reporter();
    render(
      <FailureReporterProvider report={report}>
        <MetricHistoryCard agent={AGENT} />
      </FailureReporterProvider>,
    );

    expect(await screen.findByText('这段时间没有样本，不补 0')).not.toBeNull();
    expect(screen.getAllByText('该指标没有样本').length).toBeGreaterThan(0);
  });

  it('switches to a seven-day window on demand', async () => {
    const seen: string[] = [];
    handler = async (url) => {
      seen.push(url);
      return answered(200, history([point(Date.now(), 10, 50, 60)]));
    };
    const { report } = reporter();
    render(
      <FailureReporterProvider report={report}>
        <MetricHistoryCard agent={AGENT} />
      </FailureReporterProvider>,
    );
    await screen.findByLabelText('CPU 历史曲线');

    await userEvent.click(screen.getByText('7 天'));

    await waitFor(() => expect(seen.length).toBeGreaterThan(1));
    const latest = seen.at(-1) ?? '';
    const from = Number(new URL(latest, 'http://x').searchParams.get('from'));
    const to = Number(new URL(latest, 'http://x').searchParams.get('to'));
    expect(to - from).toBe(7 * 24 * 60 * 60 * 1000);
  });

  it('keeps a refusal beside the chart and re-reads on retry', async () => {
    let reads = 0;
    handler = async () => {
      reads += 1;
      return reads === 1
        ? answered(503, { error: 'no history', code: 'INTERNAL_ERROR' })
        : answered(200, history([point(Date.now(), 10, 50, 60)]));
    };
    const { report, slot } = reporter();
    render(
      <FailureReporterProvider report={report}>
        <MetricHistoryCard agent={AGENT} />
      </FailureReporterProvider>,
    );

    await waitFor(() => expect(document.querySelector('.lp-inline-failures')).not.toBeNull());
    // A read-level refusal is not the shell's: only the cleared answer reaches the global slot.
    expect(slot.mock.calls.every(([answer]) => answer === null)).toBe(true);
    expect(screen.queryByLabelText('CPU 历史曲线')).toBeNull();

    await userEvent.click(screen.getByRole('button', { name: /重\s*试/ }));

    expect(await screen.findByLabelText('CPU 历史曲线')).not.toBeNull();
    expect(reads).toBeGreaterThan(1);
    expect(document.querySelector('.lp-inline-failures')).toBeNull();
  });
});
