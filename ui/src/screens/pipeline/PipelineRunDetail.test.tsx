// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { ReactNode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { PipelineRunView, PipelineStageView, PermissionView } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { PermissionProvider, usePermissions } from '../../permissions/PermissionProvider';
import { PERMISSIVE } from '../../test/permissions';
import { PipelineRunDetail } from './PipelineRunDetail';

vi.mock('./PipelineRunGraph', () => ({ PipelineRunGraph: () => null }));
vi.mock('./PipelineChainEvents', () => ({ PipelineChainEvents: () => null }));

const RUN: PipelineRunView = {
  id: 'run-1',
  definitionId: 'pipe-1',
  definitionVersion: 1,
  runNo: 7,
  status: 'FAILED',
  triggerSource: 'MANUAL',
  triggeredBy: 'owner',
  rerunOf: null,
  cancelRequestedAtEpochMillis: null,
  startedAtEpochMillis: 1,
  endedAtEpochMillis: 2,
  errorCode: null,
  errorMessage: null,
  definitionSnapshot: {
    name: 'release',
    description: '',
    enabled: true,
    definitionVersion: 1,
    deliveryFailureAffectsRun: false,
    stages: [],
  },
  formatVersion: 2,
  definitionRevision: null,
  executionMode: 'EXECUTE',
  activeSlot: null,
  concurrencyKey: null,
  queueState: null,
  queuedAtEpochMillis: null,
  queueExpiresAtEpochMillis: null,
  parentRunId: null,
  rootRunId: null,
  parentStageRunId: null,
  callDepth: 0,
  chainDepth: 0,
  parameters: {},
  outputs: {},
};

const APPROVAL_STAGE: PipelineStageView = {
  stageRunId: 'stage-approval',
  stageKey: 'approval',
  attempt: 1,
  targetKey: '',
  status: 'WAITING_APPROVAL',
  configVersion: 1,
  configJson: '{}',
  resolvedConfigJson: '{}',
  targetKind: null,
  targetId: null,
  upstreamStageRunId: null,
  buildRunId: null,
  releaseBatchId: null,
  releaseBatchIds: [],
  scriptRunId: null,
  commandRunId: null,
  notificationDeliveryId: null,
  runnerId: null,
  reason: null,
  errorCode: null,
  errorMessage: null,
  cancelRequestedAtEpochMillis: null,
  cancelAckResult: null,
  cancelAckAtEpochMillis: null,
  startedAtEpochMillis: 1,
  endedAtEpochMillis: null,
  notificationStatus: null,
  notificationAttempts: null,
  notificationLastError: null,
  approval: {
    id: 'approval-1',
    stageRunId: 'stage-approval',
    status: 'PENDING',
    requestedAtEpochMillis: 1,
    deadlineAtEpochMillis: 2,
    approverIds: ['approver-1'],
    decidedAtEpochMillis: null,
    decidedBy: null,
    comment: null,
    votes: [],
  },
  attemptStageRunId: null,
  rowRole: 'AGGREGATE',
  instanceKey: '',
  instanceIndex: 0,
  matrixValuesJson: '{}',
  aggregateStageRunId: null,
  parentStageRunId: null,
  maxAttempts: 1,
  currentAttempt: 1,
  nextRetryAtEpochMillis: null,
  lastFailureCode: null,
  conditionResult: null,
  joinResult: null,
  outputs: {},
  concurrencyKey: null,
  queueState: null,
  priority: 5,
  queuedAtEpochMillis: null,
  queueExpiresAtEpochMillis: null,
  claimToken: null,
  claimExpiresAtEpochMillis: null,
};

const FAILED_STAGE: PipelineStageView = {
  ...APPROVAL_STAGE,
  stageRunId: 'stage-failed',
  stageKey: 'build',
  status: 'FAILED',
  approval: null,
};

const report: Reporter = () => vi.fn();
let run: PipelineRunView;
let stages: PipelineStageView[];

beforeEach(() => {
  run = RUN;
  stages = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string | URL, init?: RequestInit) => {
      const text = String(url);
      if (text === '/api/v1/csrf') {
        return new Response(JSON.stringify({ token: 'csrf', headerName: 'X-CSRF' }), {
          headers: { 'Content-Type': 'application/json' },
        });
      }
      if (text.endsWith('/rerun') && init?.method === 'POST') {
        return new Response(JSON.stringify({ id: 'run-2' }), {
          status: 202,
          headers: { 'Content-Type': 'application/json' },
        });
      }
      if (text.endsWith('/stages')) {
        return new Response(JSON.stringify(stages), {
          headers: { 'Content-Type': 'application/json' },
        });
      }
      if (text.endsWith('/artifacts')) {
        return new Response('[]', { headers: { 'Content-Type': 'application/json' } });
      }
      if (text === '/api/v1/pipeline-runs/run-1') {
        return new Response(JSON.stringify(run), {
          headers: { 'Content-Type': 'application/json' },
        });
      }
      return new Response('{}', { status: 404 });
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  window.history.replaceState(null, '', '#');
  vi.restoreAllMocks();
});

function PermissionsReady({ children }: { children: ReactNode }) {
  const { loaded } = usePermissions();
  return loaded ? children : null;
}

function renderRun(actions: string[] = PERMISSIVE.actions, onBack = vi.fn()) {
  const permissions: PermissionView = { ...PERMISSIVE, actions };
  return render(
    <PermissionProvider tenant="t-1" loader={async () => permissions}>
      <PermissionsReady>
        <FailureReporterProvider report={report}>
          <PipelineRunDetail runId="run-1" definitionId="pipe-1" onBack={onBack} />
        </FailureReporterProvider>
      </PermissionsReady>
    </PermissionProvider>,
  );
}

describe('PipelineRunDetail', () => {
  it('names and focuses the run heading after the first read, and preserves back navigation', async () => {
    const onBack = vi.fn();
    const user = userEvent.setup();
    renderRun(PERMISSIVE.actions, onBack);

    const heading = await screen.findByRole('heading', { name: 'release · #7', level: 2 });
    await waitFor(() => expect(document.activeElement).toBe(heading));
    expect(heading.tabIndex).toBe(-1);
    expect(heading.getAttribute('aria-label')).toBe('release · #7');

    await user.click(screen.getByRole('button', { name: /流\s*水\s*线/ }));
    expect(onBack).toHaveBeenCalledOnce();
  });

  it('keeps rerun on the existing run route after a successful write', async () => {
    const user = userEvent.setup();
    renderRun();

    await user.click(await screen.findByRole('button', { name: /重\s*跑/ }));

    await waitFor(() => expect(window.location.hash).toBe('#/pipelines/runs/pipe-1/run-2'));
  });

  it('does not render cancel, retry or approval actions without their permissions', async () => {
    run = { ...RUN, status: 'RUNNING' };
    stages = [APPROVAL_STAGE, FAILED_STAGE];
    renderRun(['READ_PIPELINES', 'READ_PIPELINE_DETAILS']);

    expect(await screen.findByText(/审批状态/)).toBeTruthy();
    expect(screen.queryByRole('button', { name: /取\s*消/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /重\s*试\s*阶\s*段/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /批\s*准/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /拒\s*绝/ })).toBeNull();
  });
});
