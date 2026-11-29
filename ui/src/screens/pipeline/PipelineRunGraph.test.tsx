import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { PipelineGraphNode } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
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
      <PipelineRunGraph
        runId="run-1"
        active
        snapshot={null}
        report={report}
        onInspectStage={inspect}
      />,
    );

    await userEvent.click(await screen.findByRole('button', { name: 'select-build' }));
    expect(await screen.findByText('build · FAILED')).toBeTruthy();
    expect(screen.getByText(/build — 上游成功/)).toBeTruthy();
    await userEvent.click(screen.getByRole('button', { name: '阶段日志' }));
    expect(inspect).toHaveBeenCalledWith('build');
    await userEvent.click(screen.getByRole('button', { name: '展开实例' }));
    await waitFor(() => expect(screen.getByRole('button', { name: '折叠实例' })).toBeTruthy());
  });
});
