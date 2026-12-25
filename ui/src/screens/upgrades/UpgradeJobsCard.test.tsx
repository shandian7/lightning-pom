// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { listUpgradeJobs, type Failure, type UpgradeJobView } from '../../api/api';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { UpgradeJobsCard } from './UpgradeJobsCard';

vi.mock('../../api/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../api/api')>();
  return { ...actual, listUpgradeJobs: vi.fn() };
});

const JOB: UpgradeJobView = {
  id: 'job-1',
  target: 'AGENT',
  tenantId: 't-1',
  agentId: 'ag-1',
  fromVersion: '1.0.0',
  toVersion: '2.0.0',
  stage: 'DOWNLOADING',
  percent: 50,
  detail: '',
  packageName: 'agent',
  packageSha256: 'a'.repeat(64),
  createdBy: 'u-1',
  createdAt: '2026-11-30T00:00:00Z',
  updatedAt: '2026-11-30T00:00:00Z',
  inFlight: true,
};

const DONE = { ...JOB, stage: 'SUCCEEDED', percent: 100, inFlight: false };
let visibility: DocumentVisibilityState;

beforeEach(() => {
  vi.useFakeTimers();
  visibility = 'visible';
  Object.defineProperty(document, 'visibilityState', {
    configurable: true,
    get: () => visibility,
  });
});

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.clearAllMocks();
  Reflect.deleteProperty(document, 'visibilityState');
});

async function flush() {
  await act(async () => {
    await vi.advanceTimersByTimeAsync(0);
  });
}

describe('upgrade job polling', () => {
  it('keeps a refused read on the card and retries it there', async () => {
    const failure: Failure = {
      kind: 'forbidden',
      code: 'FORBIDDEN',
      message: { text: 'principal may not READ_UPGRADES' },
      detail: { key: 'failure.forbidden' },
    };
    vi.mocked(listUpgradeJobs).mockResolvedValueOnce(failure).mockResolvedValueOnce([JOB]);
    render(
      <FailureReporterProvider report={() => () => {}}>
        <UpgradeJobsCard target="AGENT" />
      </FailureReporterProvider>,
    );
    await flush();

    expect(screen.getByText('这个账号在当前租户里做不了这件事')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    await flush();

    expect(listUpgradeJobs).toHaveBeenCalledTimes(2);
    expect(screen.queryByText('这个账号在当前租户里做不了这件事')).toBeNull();
    expect(screen.getByText('下载中')).toBeTruthy();
  });

  it('polls while a job is in flight and stops after it settles', async () => {
    vi.mocked(listUpgradeJobs).mockResolvedValueOnce([JOB]).mockResolvedValueOnce([DONE]);
    render(
      <FailureReporterProvider report={() => () => {}}>
        <UpgradeJobsCard target="AGENT" />
      </FailureReporterProvider>,
    );
    await flush();
    expect(listUpgradeJobs).toHaveBeenCalledTimes(1);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(3_000);
    });
    expect(listUpgradeJobs).toHaveBeenCalledTimes(2);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(10_000);
    });
    expect(listUpgradeJobs).toHaveBeenCalledTimes(2);
  });

  it('does not poll while hidden and refreshes once when visible again', async () => {
    visibility = 'hidden';
    vi.mocked(listUpgradeJobs).mockResolvedValue([JOB]);
    render(
      <FailureReporterProvider report={() => () => {}}>
        <UpgradeJobsCard target="AGENT" />
      </FailureReporterProvider>,
    );
    await flush();
    await act(async () => {
      await vi.advanceTimersByTimeAsync(5_000);
    });
    expect(listUpgradeJobs).toHaveBeenCalledTimes(1);

    visibility = 'visible';
    await act(async () => {
      document.dispatchEvent(new Event('visibilitychange'));
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(listUpgradeJobs).toHaveBeenCalledTimes(2);
  });
});
