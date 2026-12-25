// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { DockerCard } from './DockerCard';
import type { Reporter } from '../../../components/FailureAlert';
import { FailureReporterProvider } from '../../../components/FailureReporter';
import { GrantAll } from '../../../test/permissions';

/**
 * The Docker console is a thin client of shapes the backend slices already guard, and these cases hold the
 * four behaviors the console itself adds: the lifecycle write reloads the list it changed, the log stream's
 * terminal line is shown as the sentence the backend sent, the exec transcript grows by polling with the
 * caller's last sequence, and a pull is a 202 plus a watch that ends in a reload. The registries pane's one
 * claim of its own is that a secret goes in and never comes back out.
 */

const AGENT = {
  id: 'agent-1',
  name: 'edge-1',
  publicKeyFingerprint: 'SHA-256:abc',
  agentVersion: 'test',
  enrolledAtEpochMillis: Date.parse('2026-11-12T00:00:00.000Z'),
  lastSeenAtEpochMillis: Date.parse('2026-11-13T00:00:00.000Z'),
  revokedAtEpochMillis: null,
  versionMatches: true,
};

// One stable write for every slot: the real machine memoizes the per-owner writer, and a fresh function per
// render would restart every load effect that names its reporter - which is how the first run of this file
// looped the images pane to death.
const write = vi.fn();
const report: Reporter = () => write;

type Handler = (url: string, init: RequestInit | undefined) => Promise<Response>;

let handler: Handler;
const calls: { url: string; method: string; body?: unknown }[] = [];

function record(url: string, init: RequestInit | undefined): void {
  calls.push({
    url: String(url),
    method: init?.method ?? 'GET',
    body: init?.body === undefined ? undefined : JSON.parse(String(init.body)),
  });
}

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json', 'X-LightningPom-Truncated': 'false' },
  });
}

function empty(status = 204): Response {
  return new Response(null, { status });
}

function ndjson(lines: object[]): Response {
  const encoder = new TextEncoder();
  const body = new ReadableStream({
    start(controller) {
      for (const line of lines) {
        controller.enqueue(encoder.encode(`${JSON.stringify(line)}\n`));
      }
      controller.close();
    },
  });
  return new Response(body, {
    status: 200,
    headers: { 'Content-Type': 'application/x-ndjson', 'X-LightningPom-Truncated': 'false' },
  });
}

function containers(state: string): Response {
  return json([
    {
      id: 'c1aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
      name: 'web',
      image: 'nginx:1.27',
      state,
      status: 'Up 2 minutes',
    },
  ]);
}

async function flush(): Promise<void> {
  await act(async () => {
    await Promise.resolve();
  });
}

/** The confirm of an open Popconfirm: stop/restart/pause ask before they write. */
async function confirmPopconfirm(): Promise<void> {
  const pop = await waitFor(() => {
    const element = document.querySelector('.ant-popconfirm');
    expect(element).not.toBeNull();
    return element as HTMLElement;
  });
  fireEvent.click(within(pop).getByRole('button', { name: /确\s*认/ }));
}

/** Pick the mocked `web` container in the `ContainerSelect` owned by the pane at `index`. */
async function pickContainer(index = 0): Promise<void> {
  const picker = screen.getAllByRole('combobox', { name: '容器' })[index];
  if (picker === undefined) {
    throw new Error('the container selector is not rendered');
  }
  fireEvent.mouseDown(picker.closest('.ant-select-selector') ?? picker);
  const dropdown = await waitFor(() => {
    const items = document.querySelectorAll(
      '.ant-select-dropdown:not(.ant-select-dropdown-hidden)',
    );
    const last = items[items.length - 1];
    expect(last).toBeDefined();
    return last as HTMLElement;
  });
  fireEvent.click(await within(dropdown).findByText('web'));
}

async function advance(ms: number): Promise<void> {
  await act(async () => {
    await vi.advanceTimersByTimeAsync(ms);
  });
}

beforeEach(() => {
  // Time advances on its own (waitFor and antd's renders keep working) while the explicit advances below
  // drive the exec poll and the pull watch, whose cadences are what the assertions are about.
  vi.useFakeTimers({ shouldAdvanceTime: true });
  calls.length = 0;
  handler = () => {
    throw new Error(`unrouted fetch: ${calls.at(-1)?.url ?? '?'}`);
  };
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string | URL, init?: RequestInit) => {
      const urlText = String(url);
      record(urlText, init);
      return handler(urlText, init);
    }),
  );
});

afterEach(() => {
  cleanup();
  // The exec pane persists its session id across mounts on purpose; a test that leaves one behind would
  // have the next test's mount re-attach onto an unrouted session id.
  window.sessionStorage.clear();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe('the containers tab', () => {
  it('lists what the engine answered and shows a running container', async () => {
    handler = (url) => {
      if (url.includes('/docker/containers')) {
        return Promise.resolve(containers('running'));
      }
      return Promise.resolve(json([]));
    };
    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <DockerCard agent={AGENT} />
        </FailureReporterProvider>
      </GrantAll>,
    );
    await screen.findByText('web');
    expect(screen.getByText('running')).toBeTruthy();
  });

  it('posts the stop to the container route and reads the list again', async () => {
    let reads = 0;
    handler = (url, init) => {
      const method = init?.method ?? 'GET';
      if (url.includes('/docker/containers') && method === 'GET') {
        reads += 1;
        return Promise.resolve(containers(reads === 1 ? 'running' : 'exited'));
      }
      if (url.includes('/docker/containers/c1aaa') && url.endsWith('/stop')) {
        return Promise.resolve(empty());
      }
      return Promise.resolve(json([]));
    };
    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <DockerCard agent={AGENT} />
        </FailureReporterProvider>
      </GrantAll>,
    );
    await screen.findByText('web');
    fireEvent.click(screen.getByRole('button', { name: /停\s*止/ }));
    await confirmPopconfirm();
    await flush();
    expect(reads).toBe(2);
    expect(
      calls.some(
        (call) =>
          call.method === 'POST' &&
          call.url.endsWith('/docker/containers/c1aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa/stop'),
      ),
    ).toBe(true);
    await screen.findByText('exited');
  });
});

describe('the log stream', () => {
  function routeLogs(lines: object[]): void {
    handler = (url) => {
      if (url.includes('/logs')) {
        return Promise.resolve(ndjson(lines));
      }
      if (url.includes('/docker/containers')) {
        return Promise.resolve(containers('running'));
      }
      return Promise.resolve(json([]));
    };
  }

  it('renders a snapshot and says the stream completed', async () => {
    routeLogs([{ text: 'line one' }, { closed: 'COMPLETED' }]);
    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <DockerCard agent={AGENT} />
        </FailureReporterProvider>
      </GrantAll>,
    );
    fireEvent.click(screen.getByRole('tab', { name: '日志' }));
    await flush();
    await pickContainer(0);
    fireEvent.click(screen.getByRole('button', { name: '读日志' }));
    await screen.findByText(/line one/);
    await screen.findByText('流已结束：COMPLETED');
    expect(calls.some((call) => call.url.includes('tail=200&follow=false'))).toBe(true);
  });

  it('shows a failure that arrived inside the stream as its reason', async () => {
    routeLogs([{ text: 'half a line' }, { failed: 'SLOW_CONSUMER' }]);
    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <DockerCard agent={AGENT} />
        </FailureReporterProvider>
      </GrantAll>,
    );
    fireEvent.click(screen.getByRole('tab', { name: '日志' }));
    await flush();
    await pickContainer(0);
    fireEvent.click(screen.getByRole('button', { name: '读日志' }));
    await screen.findByText('流以失败结束：SLOW_CONSUMER');
  });
});

describe('the exec terminal', () => {
  function routeExec(pollAnswer: object): { polls: () => number } {
    let polls = 0;
    handler = (url, init) => {
      const method = init?.method ?? 'GET';
      // The poll URL contains /docker/containers too, so it is routed before the list read.
      if (url.includes('/exec/e-1?after=') && method === 'GET') {
        polls += 1;
        return Promise.resolve(json(pollAnswer));
      }
      if (url.endsWith('/exec') && method === 'POST') {
        return Promise.resolve(json({ execId: 'e-1' }, 202));
      }
      if (url.includes('/docker/containers') && method === 'GET') {
        return Promise.resolve(containers('running'));
      }
      return Promise.resolve(json([]));
    };
    return { polls: () => polls };
  }

  it('opens a session, grows the transcript by polling and answers the exit code', async () => {
    const routed = routeExec({
      chunks: [{ seq: 1, stream: 'STDOUT', text: 'hello from exec' }],
      exitCode: 0,
      failed: null,
      running: false,
    });
    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <DockerCard agent={AGENT} />
        </FailureReporterProvider>
      </GrantAll>,
    );
    fireEvent.click(screen.getByRole('tab', { name: '命令会话' }));
    await flush();
    await pickContainer(0);
    fireEvent.click(screen.getByRole('button', { name: '打开会话' }));
    await screen.findByText(/e-1/);
    await advance(800);
    await screen.findByText(/hello from exec/);
    await screen.findByText('已退出，退出码 0');
    expect(routed.polls()).toBe(1);
    const open = calls.find((call) => call.method === 'POST' && call.url.endsWith('/exec'));
    expect(open?.body).toEqual({ command: ['/bin/sh', '-c', 'echo hello from docker exec'] });
  });

  it('writes stdin to the input route of the open session', async () => {
    routeExec({ chunks: [], exitCode: null, failed: null, running: true });
    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <DockerCard agent={AGENT} />
        </FailureReporterProvider>
      </GrantAll>,
    );
    fireEvent.click(screen.getByRole('tab', { name: '命令会话' }));
    await flush();
    await pickContainer(0);
    fireEvent.click(screen.getByRole('button', { name: '打开会话' }));
    await screen.findByText(/e-1/);
    fireEvent.change(screen.getByPlaceholderText('写到进程 stdin 的文本'), {
      target: { value: 'echo hi' },
    });
    fireEvent.click(screen.getByRole('button', { name: /发\s*送/ }));
    await flush();
    const input = calls.find((call) => call.url.includes('/exec/e-1/input'));
    expect(input?.method).toBe('POST');
    expect(input?.body).toEqual({ text: 'echo hi' });
  });

  /**
   * The poll is self-scheduling, not an interval: a 1.2-second answer against an 800-millisecond cadence
   * used to overlap its successor, both reads carrying the same last sequence, and the same chunks landed
   * in the transcript twice. One answer at a time means one poll in flight no matter how slow it is.
   */
  it('aSlowPollAnswerNeverOverlapsItsSuccessor', async () => {
    let polls = 0;
    let release: (() => void) | null = null;
    handler = (url, init) => {
      const method = init?.method ?? 'GET';
      if (url.includes('/exec/e-slow?after=') && method === 'GET') {
        polls += 1;
        return new Promise<Response>((resolve) => {
          release = () =>
            resolve(
              json({
                chunks: [{ seq: 1, stream: 'STDOUT', text: 'slow transcript' }],
                exitCode: null,
                failed: null,
                running: true,
              }),
            );
        });
      }
      if (url.endsWith('/exec') && method === 'POST') {
        return Promise.resolve(json({ execId: 'e-slow' }, 202));
      }
      if (url.includes('/docker/containers') && method === 'GET') {
        return Promise.resolve(containers('running'));
      }
      return Promise.resolve(json([]));
    };
    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <DockerCard agent={AGENT} />
        </FailureReporterProvider>
      </GrantAll>,
    );
    fireEvent.click(screen.getByRole('tab', { name: '命令会话' }));
    await flush();
    await pickContainer(0);
    fireEvent.click(screen.getByRole('button', { name: '打开会话' }));
    await screen.findByText(/e-slow/);
    // Two cadence ticks pass while the first answer is still being held by the server.
    await advance(800);
    await advance(800);
    expect(polls).toBe(1);
    (release as (() => void) | null)?.();
    await flush();
    await advance(800);
    expect(polls).toBe(2);
    const reads = calls
      .filter((call) => call.url.includes('/exec/e-slow?after='))
      .map((call) => call.url);
    expect(reads.every((url) => url.endsWith('after=0') || url.endsWith('after=1'))).toBe(true);
    const transcript = screen.getByText(/slow transcript/);
    expect(transcript.textContent?.split('slow transcript').length).toBe(2);
  });

  /**
   * Leaving the pane releases the session the way the log pane aborts its stream: the agent runs one exec
   * at a time, and an abandoned interactive shell would hold that slot until it exits on its own - which
   * it may never do. The stored id survives the unmount on purpose: a cancel whose request did not land
   * is exactly the case the next mount's re-attach exists for.
   */
  it('unmountingCancelsTheSessionAndKeepsTheIdForTheNextMount', async () => {
    routeExec({ chunks: [], exitCode: null, failed: null, running: true });
    const first = render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <DockerCard agent={AGENT} />
        </FailureReporterProvider>
      </GrantAll>,
    );
    fireEvent.click(screen.getByRole('tab', { name: '命令会话' }));
    await flush();
    await pickContainer(0);
    fireEvent.click(screen.getByRole('button', { name: '打开会话' }));
    await screen.findByText(/e-1/);
    first.unmount();
    await flush();

    const cancel = calls.find((call) => call.method === 'DELETE' && call.url.includes('/exec/e-1'));
    expect(cancel).toBeTruthy();

    // The id outlives the cancel attempt: the next mount re-attaches and asks the view where it left
    // off, instead of opening a second session onto a slot that may still be busy.
    const second = render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <DockerCard agent={AGENT} />
        </FailureReporterProvider>
      </GrantAll>,
    );
    fireEvent.click(screen.getByRole('tab', { name: '命令会话' }));
    await flush();
    await advance(50);
    await flush();
    expect(
      calls.some((call) => call.method === 'GET' && call.url.includes('/exec/e-1?after=')),
    ).toBe(true);
    expect(screen.getByText(/e-1/)).toBeTruthy();
    second.unmount();
    await flush();
  });
});

describe('the images tab', () => {
  it('watches a pull to completion and reads the images again', async () => {
    let pulls = 0;
    handler = (url, init) => {
      const method = init?.method ?? 'GET';
      if (url.includes('/docker/images/pulls/p-1')) {
        pulls += 1;
        return Promise.resolve(
          pulls === 1
            ? json({
                id: 'p-1',
                image: 'nginx:1.27',
                state: 'RUNNING',
                status: 'Downloading',
                current: 1,
                total: 4,
                reason: null,
                updatedAtEpochMillis: Date.parse('2026-11-13T00:00:00.000Z'),
              })
            : json({
                id: 'p-1',
                image: 'nginx:1.27',
                state: 'SUCCEEDED',
                status: 'done',
                current: 4,
                total: 4,
                reason: null,
                updatedAtEpochMillis: Date.parse('2026-11-13T00:00:00.000Z'),
              }),
        );
      }
      if (url.includes('/docker/images/pull') && method === 'POST') {
        return Promise.resolve(json({ pullId: 'p-1' }, 202));
      }
      if (url.includes('/docker/images')) {
        return Promise.resolve(
          json([
            {
              id: 'i-1',
              repoTags: ['nginx:1.27'],
              sizeBytes: 187_000_000,
              createdEpochSeconds: 1_700_000_000,
            },
          ]),
        );
      }
      if (url.includes('/docker/containers')) {
        return Promise.resolve(json([]));
      }
      if (url.startsWith('/api/v1/docker-registries')) {
        return Promise.resolve(json({ records: [], total: 0, size: 200, current: 1, pages: 0 }));
      }
      return Promise.resolve(json([]));
    };
    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <DockerCard agent={AGENT} />
        </FailureReporterProvider>
      </GrantAll>,
    );
    fireEvent.click(screen.getByRole('tab', { name: '镜像' }));
    await screen.findByText('nginx:1.27');
    const imageReads = calls.filter(
      (call) => call.url.endsWith('/docker/images') && call.method === 'GET',
    ).length;
    fireEvent.change(screen.getByPlaceholderText('镜像引用，如 nginx:1.27'), {
      target: { value: 'nginx:1.27' },
    });
    fireEvent.click(screen.getByRole('button', { name: /拉\s*取/ }));
    await screen.findByText(/拉取中/);
    await advance(1000);
    await screen.findByText(/拉取完成/);
    await advance(1000);
    expect(
      calls.filter((call) => call.url.endsWith('/docker/images') && call.method === 'GET').length,
    ).toBeGreaterThan(imageReads);
    expect(pulls).toBe(2);
  });

  /**
   * A machine without docker answers 409, and a refusal is an answer: the table settles on its empty state
   * and the reason stays beside the table it belongs to. Before this, the spinner's condition was "nothing
   * has been read", so any refusal - 409, 502, 504, 503 - left the pane spinning forever. The retry is the
   * same read, not a second request path.
   */
  it('settles the containers table when the engine refuses the read', async () => {
    write.mockClear();
    let reads = 0;
    handler = async (url) => {
      if (url.includes('/docker/containers')) {
        reads += 1;
        return reads === 1
          ? json({ error: 'docker is not supported', code: 'DOCKER_NOT_SUPPORTED' }, 409)
          : containers('running');
      }
      return json([]);
    };
    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <DockerCard agent={AGENT} />
        </FailureReporterProvider>
      </GrantAll>,
    );

    await screen.findByText('DOCKER_NOT_SUPPORTED');
    expect(document.querySelector('.lp-inline-failures')).not.toBeNull();
    expect(document.querySelector('.ant-table-loading')).toBeNull();
    // A read-level refusal is not the shell's: nothing reaches the global slot.
    expect(
      write.mock.calls.some(
        (call) => (call[0] as { code?: string })?.code === 'DOCKER_NOT_SUPPORTED',
      ),
    ).toBe(false);

    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));

    await screen.findByText('web');
    expect(reads).toBeGreaterThan(1);
    expect(document.querySelector('.lp-inline-failures')).toBeNull();
  });
});

describe('the networks tab', () => {
  it('keeps a refused network read beside its table and re-reads on retry', async () => {
    let reads = 0;
    handler = async (url) => {
      if (url.endsWith('/docker/networks')) {
        reads += 1;
        return reads === 1
          ? json({ error: 'no engine', code: 'DOCKER_NOT_SUPPORTED' }, 409)
          : json([{ id: 'n1', name: 'bridge', driver: 'bridge', scope: 'local' }]);
      }
      if (url.includes('/docker/containers')) {
        return containers('running');
      }
      return json([]);
    };
    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <DockerCard agent={AGENT} />
        </FailureReporterProvider>
      </GrantAll>,
    );

    fireEvent.click(screen.getByRole('tab', { name: '网络' }));
    await screen.findByText('DOCKER_NOT_SUPPORTED');
    expect(document.querySelector('.lp-inline-failures')).not.toBeNull();

    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));

    expect((await screen.findAllByText('bridge')).length).toBeGreaterThan(0);
    expect(reads).toBeGreaterThan(1);
  });
});

describe('the image list', () => {
  it('keeps a refused image read beside its table and re-reads on retry', async () => {
    let reads = 0;
    handler = async (url) => {
      if (url.endsWith('/docker/images')) {
        reads += 1;
        return reads === 1
          ? json({ error: 'no engine', code: 'DOCKER_NOT_SUPPORTED' }, 409)
          : json([
              {
                id: 'i-1',
                repoTags: ['nginx:1.27'],
                sizeBytes: 1,
                createdEpochSeconds: 1_700_000_000,
              },
            ]);
      }
      if (url.includes('/docker/containers')) {
        return containers('running');
      }
      if (url.startsWith('/api/v1/docker-registries')) {
        return json({ records: [], total: 0, size: 200, current: 1, pages: 0 });
      }
      return json([]);
    };
    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <DockerCard agent={AGENT} />
        </FailureReporterProvider>
      </GrantAll>,
    );

    fireEvent.click(screen.getByRole('tab', { name: '镜像' }));
    await screen.findByText('DOCKER_NOT_SUPPORTED');

    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));

    await screen.findByText('nginx:1.27');
    expect(reads).toBeGreaterThan(1);
  });
});
