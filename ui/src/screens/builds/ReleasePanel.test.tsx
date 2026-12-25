// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, type Mock, vi } from 'vitest';
import type { Failure } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { ReleasePanel } from './ReleasePanel';

function answered(status: number, body: object): Response {
  return new Response(JSON.stringify(body), { status });
}

type Handler = (url: string, init?: RequestInit) => Promise<Response>;
let handler: Handler;

/** The wire shape every paged list answers. */
const page = <T,>(rows: T[]) => ({
  records: rows,
  total: rows.length,
  size: 10,
  current: 1,
  pages: rows.length === 0 ? 0 : 1,
});

beforeEach(() => {
  handler = async () => answered(404, {});
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: RequestInit) => handler(url, init)),
  );
});

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

function reporter() {
  const slots = new Map<string, Mock<(answer: Failure | null) => void>>();
  const report: Reporter = (owner: string) => {
    let write = slots.get(owner);
    if (write === undefined) {
      write = vi.fn<(answer: Failure | null) => void>();
      slots.set(owner, write);
    }
    return write;
  };
  return { report, slots };
}

const CONFIG = {
  id: 'cfg-1',
  name: 'widget',
  type: 'SHELL' as const,
  repositoryId: 'repo-1',
  branch: 'main',
  buildCommand: 'mvn -B package',
  dockerfile: null,
  imageTag: null,
  artifactPaths: ['target/app.jar'],
  retentionDays: 14,
  scheduleCron: null,
  newCommitOnly: false,
  updatedAtEpochMillis: 1_700_000_000_000,
};

const RUN = {
  id: 'run-2',
  buildNo: 8,
  status: 'SUCCEEDED' as const,
  exitCode: 0,
  failureReason: null,
  commitSha: '0123456789abcdef',
  sourceRevision: null,
  runnerId: 'runner-1',
  requestedBy: 'u-1',
  requestedAtEpochMillis: 1_700_000_000_000,
  startedAtEpochMillis: 1_700_000_001_000,
  finishedAtEpochMillis: 1_700_000_002_000,
};

const OLD_RUN = {
  ...RUN,
  id: 'run-1',
  buildNo: 7,
  requestedAtEpochMillis: 1_700_000_000_000 - 60_000,
};

const AGENT_ONE = {
  id: 'ag-1',
  name: 'edge-1',
  publicKeyFingerprint: 'SHA-256:one',
  agentVersion: '1.0.0',
  enrolledAtEpochMillis: Date.parse('2026-11-11T08:00:00Z'),
  lastSeenAtEpochMillis: Date.parse('2026-11-11T09:00:00Z'),
  revokedAtEpochMillis: null,
  versionMatches: true,
};

const AGENT_TWO = { ...AGENT_ONE, id: 'ag-2', name: 'edge-2' };

const SCRIPT = {
  id: 's-1',
  name: 'deploy',
  description: '',
  body: 'echo ok',
  kind: 'SHELL',
  defaultArgs: '',
  createdAtEpochMillis: Date.parse('2026-11-11T08:00:00Z'),
  createdBy: 'u-1',
  createdByName: 'Ann Admin',
  updatedAtEpochMillis: Date.parse('2026-11-11T09:00:00Z'),
  updatedBy: 'u-1',
  updatedByName: 'Ann Admin',
};

const TARGET_ONE = {
  id: 'rt-1',
  agentId: 'ag-1',
  rootId: 'files',
  targetPath: 'apps/widget',
  replaceExisting: false,
  status: 'SUCCEEDED',
  artifactCount: 1,
  artifactBytes: 4_096,
  startedAtEpochMillis: 1_700_000_000_000,
  finishedAtEpochMillis: 1_700_000_005_000,
  failureReason: null,
  failureDetail: null,
};

const TARGET_TWO = {
  ...TARGET_ONE,
  id: 'rt-2',
  agentId: 'ag-2',
  targetPath: 'apps/two',
  status: 'FAILED',
  artifactCount: 0,
  artifactBytes: 0,
  failureReason: 'PUSH_FAILED',
  failureDetail: 'no such root',
};

const PARTIAL_BATCH = {
  id: 'rel-2',
  configId: 'cfg-1',
  runId: 'run-2',
  status: 'PARTIAL',
  targetCount: 2,
  succeededCount: 1,
  failedCount: 1,
  preScriptId: 's-1',
  postScriptId: null,
  requestedBy: 'u-1',
  requestedAtEpochMillis: 1_700_000_100_000,
  finishedAtEpochMillis: 1_700_000_200_000,
  artifactCount: 1,
  artifactBytes: 4_096,
  failureReason: null,
  failureDetail: null,
  targets: [TARGET_ONE, TARGET_TWO],
};

const RUNNING_BATCH: Omit<typeof PARTIAL_BATCH, 'finishedAtEpochMillis'> & {
  finishedAtEpochMillis: null;
} = {
  ...PARTIAL_BATCH,
  id: 'rel-9',
  status: 'RUNNING',
  succeededCount: 0,
  failedCount: 0,
  finishedAtEpochMillis: null,
  targets: [{ ...TARGET_ONE, status: 'RUNNING' }],
};

const OLD_SUCCESS = {
  ...PARTIAL_BATCH,
  id: 'rel-1',
  runId: 'run-1',
  status: 'SUCCEEDED',
  succeededCount: 2,
  failedCount: 0,
  requestedAtEpochMillis: 1_700_000_000_000 - 60_000,
  finishedAtEpochMillis: 1_700_000_000_000 - 30_000,
  targets: [
    { ...TARGET_ONE, id: 'rt-0', targetPath: 'apps/old' },
    { ...TARGET_TWO, id: 'rt-3', status: 'SUCCEEDED', failureReason: null, failureDetail: null },
  ],
};

const STEPS = [
  {
    sequence: 1,
    targetId: null,
    agentId: null,
    rootId: null,
    targetPath: null,
    step: 'PULL',
    status: 'SUCCEEDED',
    detail: 'manifest.txt (9 bytes)',
    occurredAtEpochMillis: 1_700_000_100_000,
  },
  {
    sequence: 2,
    targetId: 'rt-2',
    agentId: 'ag-2',
    rootId: 'files',
    targetPath: 'apps/two',
    step: 'PUSH',
    status: 'FAILED',
    detail: 'PUSH_FAILED: no such root',
    occurredAtEpochMillis: 1_700_000_110_000,
  },
];

function firstButton(name: RegExp): HTMLElement {
  const button = screen.getAllByRole('button', { name })[0];
  if (button === undefined) {
    throw new Error(`no button matching ${name}`);
  }
  return button;
}

function baseHandler(
  overrides: Handler = async () => answered(404, {}),
  tracked: unknown[] = [PARTIAL_BATCH],
): Handler {
  return async (url, init) => {
    if (url === '/api/v1/csrf') {
      return answered(200, { token: 't1', headerName: 'X-CSRF' });
    }
    if (url === '/api/v1/build-configs/cfg-1/releases') {
      return answered(200, page(tracked));
    }
    // The rollback picker reads the whole history at a wider page size, so it asks with a query string.
    if (url === '/api/v1/build-configs/cfg-1/releases?current=1&size=200') {
      return answered(200, page(tracked));
    }
    if (url === '/api/v1/build-configs/cfg-1/runs?current=1&size=200') {
      return answered(200, page([RUN, OLD_RUN]));
    }
    if (url === '/api/v1/agents') {
      return answered(200, { records: [AGENT_ONE, AGENT_TWO], truncated: false, total: 2 });
    }
    if (url === '/api/v1/scripts') {
      return answered(200, { records: [SCRIPT], truncated: false, total: 1 });
    }
    if (url.startsWith('/api/v1/build-configs/cfg-1/runs/run-2/releases/rel-2/steps')) {
      return answered(200, STEPS);
    }
    return overrides(url, init);
  };
}

describe('the release panel', () => {
  it('shows each batch, its counts and the per-machine result', async () => {
    handler = baseHandler();
    const { report } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <ReleasePanel config={CONFIG} />
      </FailureReporterProvider>,
    );

    await screen.findByText('部分成功');
    expect(screen.getByText('成功 1 台 / 失败 1 台')).toBeTruthy();
    await user.click(firstButton(/步骤日志/));
    await screen.findByText('manifest.txt (9 bytes)');
    expect(screen.getAllByText('全部目标（共享步骤）').length).toBeGreaterThan(0);
    expect(screen.getByText('edge-2 · files/apps/two')).toBeTruthy();
    expect(screen.getByText('PUSH_FAILED: no such root')).toBeTruthy();
  });

  it('keeps a failed history read beside the release table and retries it', async () => {
    let fail = true;
    handler = async (url) => {
      if (url === '/api/v1/build-configs/cfg-1/releases') {
        if (fail) {
          fail = false;
          return answered(503, {
            error: 'no runner is connected and advertising build',
            code: 'BUILD_RUNNER_NO_RUNNER',
          });
        }
        return answered(200, page([PARTIAL_BATCH]));
      }
      if (url === '/api/v1/build-configs/cfg-1/releases?current=1&size=200') {
        return answered(200, page([PARTIAL_BATCH]));
      }
      if (url === '/api/v1/build-configs/cfg-1/runs?current=1&size=200') {
        return answered(200, page([RUN]));
      }
      if (url === '/api/v1/agents') {
        return answered(200, { records: [AGENT_ONE], truncated: false, total: 1 });
      }
      return answered(404, {});
    };
    const { report, slots } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <ReleasePanel config={CONFIG} />
      </FailureReporterProvider>,
    );

    expect(await screen.findByText('构建资源')).toBeTruthy();
    // The shell slot is told there is no session-level failure; the local stack owns this one.
    expect(slots.get('build-release-history')?.mock.calls.at(-1)?.[0]).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByText('部分成功')).toBeTruthy();
  });

  it('offers cancel only while running and posts the flat stop route', async () => {
    let cancelUrl: string | null = null;
    handler = baseHandler(
      async (url, init) => {
        if (init?.method === 'POST' && url.startsWith('/api/v1/build-releases/')) {
          cancelUrl = url;
          return answered(202, RUNNING_BATCH);
        }
        return answered(404, {});
      },
      [RUNNING_BATCH],
    );
    const { report } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <ReleasePanel config={CONFIG} />
      </FailureReporterProvider>,
    );

    await screen.findByText('发布中');
    const cancel = screen.getByRole('button', { name: /取消这次发布/ });
    await user.click(cancel);
    await user.click(await screen.findByRole('button', { name: /停.*止.*发.*布/ }));
    await waitFor(() => expect(cancelUrl).toBe('/api/v1/build-releases/rel-9/cancel'));
    expect(screen.queryByRole('button', { name: /仅重试失败机器/ })).toBeNull();
  });

  it('retries only the failed machines and sends their place, not the whole batch', async () => {
    let releaseBody: string | null = null;
    handler = baseHandler(async (url, init) => {
      if (url === '/api/v1/build-configs/cfg-1/runs/run-2/releases' && init?.method === 'POST') {
        releaseBody = String(init.body);
        return answered(202, { releaseId: 'rel-3' });
      }
      return answered(404, {});
    });
    const { report } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <ReleasePanel config={CONFIG} />
      </FailureReporterProvider>,
    );
    await screen.findByText('部分成功');

    const retry = screen.getByRole('button', { name: /仅重试失败机器/ });
    await user.click(retry);
    await user.click(await screen.findByRole('button', { name: '重 试' }));
    await waitFor(() => expect(releaseBody).not.toBeNull());
    const body = JSON.parse(releaseBody ?? '{}');
    expect(body.targets).toEqual([
      {
        targetAgentId: 'ag-2',
        rootId: 'files',
        path: 'apps/two',
        replaceExisting: false,
      },
    ]);
    expect(body.preScriptId).toBe('s-1');
  });

  it('copies a batch into the form with its targets and the sentence that explains why', async () => {
    handler = baseHandler();
    const { report } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <ReleasePanel config={CONFIG} />
      </FailureReporterProvider>,
    );
    await screen.findByText('部分成功');

    await user.click(firstButton(/复制此次发布/));
    await screen.findByText('已带入这次发布的目标与脚本；检查后开始发布。');
    const dialog = (await screen.findByText('发布 #8 的产物')).closest('.ant-modal') as HTMLElement;
    expect(within(dialog).getByDisplayValue('apps/widget')).toBeTruthy();
    expect(within(dialog).getByDisplayValue('apps/two')).toBeTruthy();
  });

  it('rolls back by opening the older succeeded run prefilled, and submits to that run', async () => {
    let releaseUrl: string | null = null;
    handler = baseHandler(
      async (url, init) => {
        if (url === '/api/v1/build-configs/cfg-1/runs/run-1/releases' && init?.method === 'POST') {
          releaseUrl = url;
          return answered(202, { releaseId: 'rel-4' });
        }
        return answered(404, {});
      },
      [PARTIAL_BATCH, OLD_SUCCESS],
    );
    const { report } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <ReleasePanel config={CONFIG} />
      </FailureReporterProvider>,
    );
    await screen.findByText('部分成功');

    await user.click(firstButton(/回滚到上一个成功版本/));
    await screen.findByText(/这是更早的成功版本（构建 #7）/);
    const dialog = (await screen.findByText('发布 #7 的产物')).closest('.ant-modal') as HTMLElement;
    expect(within(dialog).getByDisplayValue('apps/old')).toBeTruthy();
    await user.click(within(dialog).getByRole('button', { name: /开始发布/ }));
    await waitFor(() => expect(releaseUrl).toBe('/api/v1/build-configs/cfg-1/runs/run-1/releases'));
  });

  it('loads the rollback history pages together', async () => {
    let releaseSecond = () => {};
    const second = new Promise<Response>((resolve) => {
      releaseSecond = () =>
        resolve(answered(200, { ...page([OLD_SUCCESS]), current: 2, pages: 3, size: 200 }));
    });
    const requested: string[] = [];
    handler = async (url) => {
      if (url === '/api/v1/csrf') return answered(200, { token: 't1', headerName: 'X-CSRF' });
      if (url === '/api/v1/build-configs/cfg-1/releases?current=1&size=200') {
        return answered(200, { ...page([PARTIAL_BATCH]), pages: 3, size: 200 });
      }
      if (url === '/api/v1/build-configs/cfg-1/releases?current=2&size=200') {
        requested.push(url);
        return second;
      }
      if (url === '/api/v1/build-configs/cfg-1/releases?current=3&size=200') {
        requested.push(url);
        return answered(200, { ...page([OLD_SUCCESS]), current: 3, pages: 3, size: 200 });
      }
      if (url === '/api/v1/build-configs/cfg-1/releases')
        return answered(200, page([PARTIAL_BATCH]));
      if (url === '/api/v1/build-configs/cfg-1/runs?current=1&size=200') {
        return answered(200, page([RUN, OLD_RUN]));
      }
      if (url === '/api/v1/agents') return answered(200, page([AGENT_ONE, AGENT_TWO]));
      if (url === '/api/v1/scripts') return answered(200, page([SCRIPT]));
      return answered(404, {});
    };
    const { report } = reporter();
    render(
      <FailureReporterProvider report={report}>
        <ReleasePanel config={CONFIG} />
      </FailureReporterProvider>,
    );

    try {
      await screen.findByText('部分成功');
      await waitFor(() => expect(requested).toHaveLength(2));
    } finally {
      releaseSecond();
    }
  });

  it('polls only the batch page until a new run needs a runs refresh', async () => {
    vi.useFakeTimers();
    const requests: string[] = [];
    const base = baseHandler(async () => answered(404, {}), [RUNNING_BATCH]);
    handler = (url, init) => {
      requests.push(url);
      return base(url, init);
    };
    const { report } = reporter();
    render(
      <FailureReporterProvider report={report}>
        <ReleasePanel config={CONFIG} />
      </FailureReporterProvider>,
    );
    await act(async () => {
      await Promise.resolve();
    });

    expect(
      requests.filter((url) => url === '/api/v1/build-configs/cfg-1/runs?current=1&size=200'),
    ).toHaveLength(1);
    expect(requests.filter((url) => url === '/api/v1/agents')).toHaveLength(1);

    await act(async () => {
      vi.advanceTimersByTime(5_000);
      await Promise.resolve();
    });

    expect(requests.filter((url) => url === '/api/v1/build-configs/cfg-1/releases')).toHaveLength(
      2,
    );
    expect(
      requests.filter((url) => url === '/api/v1/build-configs/cfg-1/runs?current=1&size=200'),
    ).toHaveLength(1);
    expect(requests.filter((url) => url === '/api/v1/agents')).toHaveLength(1);
  });

  it('stops step polling when the open batch reaches a terminal state', async () => {
    vi.useFakeTimers();
    let terminal = false;
    let stepReads = 0;
    const current = () =>
      terminal
        ? { ...RUNNING_BATCH, status: 'SUCCEEDED', finishedAtEpochMillis: 1_700_000_300_000 }
        : RUNNING_BATCH;
    handler = async (url) => {
      if (url === '/api/v1/csrf') return answered(200, { token: 't1', headerName: 'X-CSRF' });
      if (url === '/api/v1/build-configs/cfg-1/releases') return answered(200, page([current()]));
      if (url === '/api/v1/build-configs/cfg-1/releases?current=1&size=200')
        return answered(200, page([current()]));
      if (url === '/api/v1/build-configs/cfg-1/runs?current=1&size=200')
        return answered(200, page([RUN, OLD_RUN]));
      if (url === '/api/v1/agents') return answered(200, page([AGENT_ONE, AGENT_TWO]));
      if (url.includes('/runs/run-2/releases/rel-9/steps')) {
        stepReads += 1;
        return answered(200, stepReads === 1 ? STEPS : []);
      }
      return answered(404, {});
    };
    const { report } = reporter();
    render(
      <FailureReporterProvider report={report}>
        <ReleasePanel config={CONFIG} />
      </FailureReporterProvider>,
    );
    await act(async () => {
      await Promise.resolve();
    });
    fireEvent.click(firstButton(/步骤日志/));
    await act(async () => {
      await Promise.resolve();
    });
    expect(screen.getByText('manifest.txt (9 bytes)')).toBeTruthy();

    terminal = true;
    await act(async () => {
      vi.advanceTimersByTime(5_000);
      await Promise.resolve();
    });
    const settledReads = stepReads;
    await act(async () => {
      vi.advanceTimersByTime(5_000);
      await Promise.resolve();
    });
    expect(stepReads).toBe(settledReads);
  });

  it('offers the rollback entry only when an earlier success exists', async () => {
    const onlySuccess = {
      ...OLD_SUCCESS,
      id: 'rel-0',
      runId: 'run-2',
    };
    handler = baseHandler(async () => answered(404, {}), [onlySuccess]);
    const { report } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <ReleasePanel config={CONFIG} />
      </FailureReporterProvider>,
    );
    await screen.findByText('已发布');

    const rollbacks = screen.getAllByRole('button', { name: /回滚到上一个成功版本/ });
    expect(rollbacks.length).toBe(1);
    expect((rollbacks[0] as HTMLButtonElement).disabled).toBe(true);
  });
});
