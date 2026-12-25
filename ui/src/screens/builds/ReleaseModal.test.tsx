// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ReactElement } from 'react';
import {
  listAgents,
  listScripts,
  startBuildRelease,
  viewBuildRelease,
  type BuildConfigView,
  type BuildReleaseView,
  type Failure,
} from '../../api/api';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { ReleaseModal } from './ReleaseModal';

vi.mock('../../api/api', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../api/api')>();
  return {
    ...actual,
    listAgents: vi.fn(),
    listScripts: vi.fn(),
    startBuildRelease: vi.fn(),
    viewBuildRelease: vi.fn(),
  };
});

const CONFIG: BuildConfigView = {
  id: 'cfg-1',
  name: 'widget',
  type: 'SHELL',
  repositoryId: 'repo-1',
  branch: 'main',
  buildCommand: 'mvn package',
  dockerfile: null,
  imageTag: null,
  artifactPaths: ['target/app.jar'],
  retentionDays: 14,
  scheduleCron: null,
  newCommitOnly: false,
  updatedAtEpochMillis: 1,
};

const RELEASE: BuildReleaseView = {
  id: 'rel-1',
  configId: CONFIG.id,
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

beforeEach(() => {
  vi.mocked(listAgents).mockResolvedValue({
    records: [
      {
        id: 'ag-1',
        name: 'edge-1',
        publicKeyFingerprint: 'SHA-256:one',
        agentVersion: '1.0.0',
        enrolledAtEpochMillis: 1,
        lastSeenAtEpochMillis: 1,
        revokedAtEpochMillis: null,
      },
    ],
    total: 1,
    size: 10,
    current: 1,
    pages: 1,
  });
  vi.mocked(listScripts).mockResolvedValue({
    records: [],
    total: 0,
    size: 10,
    current: 1,
    pages: 0,
  });
  vi.mocked(startBuildRelease).mockResolvedValue({ releaseId: RELEASE.id });
});

afterEach(() => {
  cleanup();
  vi.clearAllMocks();
});

async function flush() {
  await act(async () => {
    await Promise.resolve();
    await Promise.resolve();
  });
}

const noop = () => {};
const report = () => noop;
const withReport = (children: ReactElement) => (
  <FailureReporterProvider report={report}>{children}</FailureReporterProvider>
);

describe('release progress polling', () => {
  it('reads a submitted release once and stops after a terminal answer', async () => {
    vi.mocked(viewBuildRelease).mockResolvedValue(RELEASE);
    render(
      withReport(
        <ReleaseModal
          config={CONFIG}
          run={{ id: RELEASE.runId, buildNo: 8 }}
          initial={{
            targets: [
              {
                targetAgentId: 'ag-1',
                rootId: 'files',
                path: 'apps/widget',
                replaceExisting: false,
              },
            ],
          }}
          onClose={() => {}}
          onDone={() => {}}
        />,
      ),
    );
    await flush();
    expect(await screen.findByDisplayValue('apps/widget')).toBeTruthy();

    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: '开始发布' }));
      await Promise.resolve();
    });
    await waitFor(() => expect(viewBuildRelease).toHaveBeenCalledTimes(1));

    await act(async () => {
      await new Promise((resolve) => window.setTimeout(resolve, 1_600));
    });
    expect(viewBuildRelease).toHaveBeenCalledTimes(1);
  });

  it('keeps a failed agent read in the modal and re-reads it on retry', async () => {
    const failure: Failure = {
      kind: 'unknown',
      code: 'INTERNAL_ERROR',
      message: { text: 'control plane down' },
    };
    vi.mocked(listAgents)
      .mockResolvedValueOnce(failure)
      .mockResolvedValueOnce({
        records: [
          {
            id: 'ag-1',
            name: 'edge-1',
            publicKeyFingerprint: 'SHA-256:one',
            agentVersion: '1.0.0',
            enrolledAtEpochMillis: 1,
            lastSeenAtEpochMillis: 1,
            revokedAtEpochMillis: null,
          },
        ],
        total: 1,
        size: 10,
        current: 1,
        pages: 1,
      });

    render(
      withReport(
        <ReleaseModal
          config={CONFIG}
          run={{ id: 'run-1', buildNo: 8 }}
          onClose={() => {}}
          onDone={() => {}}
        />,
      ),
    );

    expect(await screen.findByText('control plane down')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    await waitFor(() => expect(screen.queryByText('control plane down')).toBeNull());
    expect(listAgents).toHaveBeenCalledTimes(2);
  });
});
