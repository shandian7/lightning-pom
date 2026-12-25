// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { listBuildReleaseRollbacks, type BuildReleaseView, type Failure } from '../../api/api';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { RollbackModal } from './RollbackModal';

vi.mock('../../api/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../api/api')>();
  return {
    ...actual,
    listBuildReleaseRollbacks: vi.fn(),
    rollbackBuildRelease: vi.fn(),
  };
});

const RELEASE: BuildReleaseView = {
  id: 'rel-1',
  configId: 'cfg-1',
  runId: 'run-1',
  status: 'SUCCEEDED',
  targetCount: 1,
  succeededCount: 1,
  failedCount: 0,
  preScriptId: null,
  postScriptId: null,
  requestedBy: 'u-1',
  requestedAtEpochMillis: 1,
  finishedAtEpochMillis: 2,
  artifactCount: 1,
  artifactBytes: 4,
  failureReason: null,
  failureDetail: null,
  targets: [
    {
      id: 'rt-1',
      agentId: 'ag-1',
      rootId: 'files',
      targetPath: 'apps/widget',
      replaceExisting: false,
      status: 'SUCCEEDED',
      artifactCount: 1,
      artifactBytes: 4,
      startedAtEpochMillis: 1,
      finishedAtEpochMillis: 2,
      failureReason: null,
      failureDetail: null,
    },
  ],
};

const RUNNING = {
  id: 'rollback-1',
  batchId: RELEASE.id,
  status: 'RUNNING' as const,
  targetCount: 1,
  succeededCount: 0,
  failedCount: 0,
  requestedBy: 'u-1',
  requestedAtEpochMillis: 3,
  finishedAtEpochMillis: null,
};

const SUCCEEDED = {
  ...RUNNING,
  status: 'SUCCEEDED' as const,
  finishedAtEpochMillis: 4,
  succeededCount: 1,
};

let visibility: DocumentVisibilityState;

function rollbackPage<T>(records: T[]) {
  return {
    records,
    total: records.length,
    size: 20,
    current: 1,
    pages: records.length === 0 ? 0 : 1,
  };
}

beforeEach(() => {
  vi.useFakeTimers();
  visibility = 'visible';
  Object.defineProperty(document, 'visibilityState', {
    configurable: true,
    get: () => visibility,
  });
  vi.mocked(listBuildReleaseRollbacks).mockResolvedValue(rollbackPage([]));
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

function renderModal() {
  return render(
    <FailureReporterProvider report={() => () => {}}>
      <RollbackModal
        release={RELEASE}
        agentName={(id) => id}
        onClose={() => {}}
        onDone={() => {}}
      />
    </FailureReporterProvider>,
  );
}

describe('rollback history polling', () => {
  it('does not poll when no rollback is running', async () => {
    renderModal();
    await flush();
    await act(async () => {
      await vi.advanceTimersByTimeAsync(10_000);
    });
    expect(listBuildReleaseRollbacks).toHaveBeenCalledTimes(1);
  });

  it('polls while running and stops after a terminal answer', async () => {
    vi.mocked(listBuildReleaseRollbacks)
      .mockResolvedValueOnce(rollbackPage([RUNNING]))
      .mockResolvedValueOnce(rollbackPage([SUCCEEDED]));
    renderModal();
    await flush();
    await act(async () => {
      await vi.advanceTimersByTimeAsync(2_000);
    });
    expect(listBuildReleaseRollbacks).toHaveBeenCalledTimes(2);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(10_000);
    });
    expect(listBuildReleaseRollbacks).toHaveBeenCalledTimes(2);
  });

  it('pauses while hidden and refreshes once when visible again', async () => {
    visibility = 'hidden';
    vi.mocked(listBuildReleaseRollbacks).mockResolvedValue(rollbackPage([RUNNING]));
    renderModal();
    await flush();
    await act(async () => {
      await vi.advanceTimersByTimeAsync(5_000);
    });
    expect(listBuildReleaseRollbacks).toHaveBeenCalledTimes(1);

    visibility = 'visible';
    await act(async () => {
      document.dispatchEvent(new Event('visibilitychange'));
      await Promise.resolve();
    });
    expect(listBuildReleaseRollbacks).toHaveBeenCalledTimes(2);
  });

  it('keeps a failed history read in the modal and re-reads on retry', async () => {
    const failure: Failure = {
      kind: 'unknown',
      code: 'INTERNAL_ERROR',
      message: { text: 'control plane down' },
    };
    vi.mocked(listBuildReleaseRollbacks)
      .mockResolvedValueOnce(failure)
      .mockResolvedValue(rollbackPage([]));
    renderModal();
    await flush();

    expect(screen.getByText('control plane down')).toBeTruthy();
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
      await vi.advanceTimersByTimeAsync(0);
    });
    expect(listBuildReleaseRollbacks).toHaveBeenCalledTimes(2);
  });
});
