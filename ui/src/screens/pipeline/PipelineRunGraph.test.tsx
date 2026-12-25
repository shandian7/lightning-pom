// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { PipelineGraphNode, PipelineRunView } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { PipelineRunGraph } from './PipelineRunGraph';

vi.mock('./PipelineGraphCanvas', () => ({
  PipelineGraphCanvas: (props: { onSelect: (ids: string[]) => void }) => (
    <button type="button" onClick={() => props.onSelect(['build'])}>
      select-build
    </button>
  ),
}));

const NODE: PipelineGraphNode = {
  id: 'build',
  parentId: null,
  stageKey: 'build',
  kind: 'BUILD',
  positionIndex: 0,
  status: 'FAILED',
  reason: 'PREVIOUS_FAILED',
  errorCode: 'BUILD_FAILED',
  currentAttempt: 2,
  maxAttempts: 3,
  instanceKey: '',
  instanceIndex: 0,
  targetKey: '',
  matrixValuesJson: '{}',
  startedAtEpochMillis: 1,
  endedAtEpochMillis: 2,
  durationMillis: 1,
  conditionResult: null,
  joinResult: null,
  queueState: null,
  concurrencyKey: 'deploy',
  subRunId: null,
  subRunTenantId: null,
  subRunDefinitionId: null,
  blockingReason: 'WAITING_DEPENDENCIES',
  outputs: { image: 'app:1' },
};
const CHILD: PipelineGraphNode = {
  ...NODE,
  id: 'build-instance',
  parentId: 'build',
  stageKey: 'build',
  status: 'PENDING',
  reason: null,
  errorCode: null,
  currentAttempt: 1,
  maxAttempts: 1,
  instanceKey: 'linux',
  instanceIndex: 0,
  blockingReason: null,
};
const report: Reporter = () => vi.fn();

beforeEach(() => {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string | URL) => {
      const text = String(url);
      if (text === '/api/v1/csrf')
        return new Response(JSON.stringify({ token: 'csrf', headerName: 'X-CSRF' }), {
          headers: { 'Content-Type': 'application/json' },
        });
      return new Response(
        JSON.stringify({
          nodes: [NODE, CHILD],
          edges: [
            {
              id: 'edge-1',
              from: 'build-instance',
              to: 'build',
              fromStageKey: 'build',
              toStageKey: 'build',
              when: 'SUCCESS',
              state: 'WAITING',
            },
          ],
        }),
        { headers: { 'Content-Type': 'application/json' } },
      );
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  document.querySelectorAll('.ant-modal-root, .ant-select-dropdown').forEach((el) => {
    el.remove();
  });
  vi.restoreAllMocks();
});

describe('pipeline run graph', () => {
  it('selects a blocked stage, explains edges and expands instances', async () => {
    const inspect = vi.fn();
    render(
      <FailureReporterProvider report={report}>
        <PipelineRunGraph runId="run-1" active snapshot={null} onInspectStage={inspect} />
      </FailureReporterProvider>,
    );

    await userEvent.click(await screen.findByRole('button', { name: 'select-build' }));
    expect(await screen.findByText('build · 失败')).toBeTruthy();
    expect(screen.getByText(/build — 上游成功/)).toBeTruthy();
    await userEvent.click(screen.getByRole('button', { name: '阶段日志' }));
    expect(inspect).toHaveBeenCalledWith('build');
    await userEvent.click(screen.getByRole('button', { name: '展开实例' }));
    await waitFor(() => expect(screen.getByRole('button', { name: '折叠实例' })).toBeTruthy());
  });

  it('links a cross-tenant child run and shows its owner tenant', async () => {
    const crossNode: PipelineGraphNode = {
      ...NODE,
      kind: 'PIPELINE',
      status: 'SUCCEEDED',
      reason: null,
      errorCode: null,
      subRunId: 'child-run',
      subRunTenantId: 'tenant-b',
      subRunDefinitionId: 'child-definition',
      blockingReason: null,
    };
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string | URL) => {
        const text = String(url);
        if (text === '/api/v1/csrf')
          return new Response(JSON.stringify({ token: 'csrf', headerName: 'X-CSRF' }), {
            headers: { 'Content-Type': 'application/json' },
          });
        return new Response(JSON.stringify({ nodes: [crossNode], edges: [] }), {
          headers: { 'Content-Type': 'application/json' },
        });
      }),
    );

    render(
      <FailureReporterProvider report={report}>
        <PipelineRunGraph runId="run-1" active snapshot={null} onInspectStage={vi.fn()} />
      </FailureReporterProvider>,
    );

    await userEvent.click(await screen.findByRole('button', { name: 'select-build' }));
    expect(await screen.findByText('tenant-b')).toBeTruthy();
    expect(screen.getByRole('link', { name: 'child-run' }).getAttribute('href')).toBe(
      '#/pipelines/runs/child-definition/child-run',
    );
  });

  it('does not render a child link without server authorization and explains callback failure', async () => {
    const hiddenNode: PipelineGraphNode = {
      ...NODE,
      kind: 'PIPELINE',
      status: 'SUCCEEDED',
      reason: null,
      errorCode: null,
      subRunId: null,
      subRunTenantId: null,
      subRunDefinitionId: null,
      blockingReason: 'SUBPIPELINE_CALLBACK_FAILED',
    };
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string | URL) => {
        const text = String(url);
        if (text === '/api/v1/csrf')
          return new Response(JSON.stringify({ token: 'csrf', headerName: 'X-CSRF' }), {
            headers: { 'Content-Type': 'application/json' },
          });
        return new Response(JSON.stringify({ nodes: [hiddenNode], edges: [] }), {
          headers: { 'Content-Type': 'application/json' },
        });
      }),
    );

    render(
      <FailureReporterProvider report={report}>
        <PipelineRunGraph runId="run-1" active snapshot={null} onInspectStage={vi.fn()} />
      </FailureReporterProvider>,
    );

    await userEvent.click(await screen.findByRole('button', { name: 'select-build' }));
    expect(await screen.findByText('跨租户子运行结果回传失败')).toBeTruthy();
    expect(screen.queryByRole('link', { name: 'child-run' })).toBeNull();
  });

  it('explains an ANY_TERMINAL edge and a QUORUM join result', async () => {
    const joinNode: PipelineGraphNode = {
      ...NODE,
      id: 'build',
      stageKey: 'build',
      joinResult: 'QUORUM',
      blockingReason: 'WAITING_DEPENDENCIES',
    };
    const upstream: PipelineGraphNode = {
      ...NODE,
      id: 'upstream',
      stageKey: 'upstream',
      positionIndex: 0,
      parentId: null,
      blockingReason: null,
    };
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string | URL) => {
        const text = String(url);
        if (text === '/api/v1/csrf')
          return new Response(JSON.stringify({ token: 'csrf', headerName: 'X-CSRF' }), {
            headers: { 'Content-Type': 'application/json' },
          });
        return new Response(
          JSON.stringify({
            nodes: [upstream, joinNode],
            edges: [
              {
                id: 'edge-any',
                from: 'upstream',
                to: 'build',
                fromStageKey: 'upstream',
                toStageKey: 'build',
                when: 'ANY_TERMINAL',
                state: 'WAITING',
              },
            ],
          }),
          { headers: { 'Content-Type': 'application/json' } },
        );
      }),
    );

    render(
      <FailureReporterProvider report={report}>
        <PipelineRunGraph runId="run-1" active snapshot={null} onInspectStage={vi.fn()} />
      </FailureReporterProvider>,
    );

    await userEvent.click(await screen.findByRole('button', { name: 'select-build' }));
    expect(await screen.findByText('QUORUM')).toBeTruthy();
    expect(screen.getByText(/任意终态/)).toBeTruthy();
  });

  it('shows the dry-run lineage and a windowed view of a large graph', async () => {
    const nodes: PipelineGraphNode[] = Array.from({ length: 151 }, (_, index) => ({
      ...NODE,
      id: `stage-${index}`,
      stageKey: `stage-${index}`,
      positionIndex: index,
      parentId: null,
      blockingReason: null,
    }));
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string | URL) => {
        const text = String(url);
        if (text === '/api/v1/csrf')
          return new Response(JSON.stringify({ token: 'csrf', headerName: 'X-CSRF' }), {
            headers: { 'Content-Type': 'application/json' },
          });
        return new Response(JSON.stringify({ nodes, edges: [] }), {
          headers: { 'Content-Type': 'application/json' },
        });
      }),
    );
    const run = {
      id: 'run-1',
      definitionId: 'pipe-1',
      executionMode: 'DRY_RUN',
      triggerSource: 'CHAIN',
      parentRunId: 'parent-1',
      rootRunId: 'root-1',
      callDepth: 1,
      chainDepth: 2,
    } as PipelineRunView;

    render(
      <FailureReporterProvider report={report}>
        <PipelineRunGraph runId="run-1" active snapshot={null} run={run} onInspectStage={vi.fn()} />
      </FailureReporterProvider>,
    );

    expect(await screen.findByText('试运行')).toBeTruthy();
    expect(screen.getByText('parent-1')).toBeTruthy();
    expect(screen.getByText(/可见 20 \/ 共 151 个阶段/)).toBeTruthy();
    await userEvent.click(screen.getByRole('button', { name: '显示全部' }));
    expect(screen.getByText(/可见 151 \/ 共 151 个阶段/)).toBeTruthy();
  });

  it('keeps a failed graph read in the card and re-reads on retry', async () => {
    let fail = true;
    let reads = 0;
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string | URL) => {
        const text = String(url);
        if (text === '/api/v1/csrf') {
          return new Response(JSON.stringify({ token: 'csrf', headerName: 'X-CSRF' }), {
            headers: { 'Content-Type': 'application/json' },
          });
        }
        reads += 1;
        if (fail) {
          fail = false;
          return new Response(
            JSON.stringify({ error: 'control plane down', code: 'INTERNAL_ERROR' }),
            { status: 500, headers: { 'Content-Type': 'application/json' } },
          );
        }
        return new Response(JSON.stringify({ nodes: [NODE], edges: [] }), {
          headers: { 'Content-Type': 'application/json' },
        });
      }),
    );

    render(
      <FailureReporterProvider report={report}>
        <PipelineRunGraph runId="run-1" active snapshot={null} onInspectStage={vi.fn()} />
      </FailureReporterProvider>,
    );

    expect(await screen.findByText('control plane down')).toBeTruthy();
    await userEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    await waitFor(() => expect(screen.queryByText('control plane down')).toBeNull());
    expect(reads).toBe(2);
  });
});
