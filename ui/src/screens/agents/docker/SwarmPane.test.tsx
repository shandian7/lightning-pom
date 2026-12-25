// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { SwarmPane } from './SwarmPane';
import type { Reporter } from '../../../components/FailureAlert';
import { FailureReporterProvider } from '../../../components/FailureReporter';
import { GrantAll } from '../../../test/permissions';

/**
 * The Swarm console's own claims: three manager lists render, the destructive writes carry their server-side
 * echoes (the service name, the node id, the explicit cluster confirmation), and the log drawer shows the
 * stream's terminal sentence the backend sent.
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

const SERVICE = {
  id: 'svc-1',
  name: 'web',
  image: 'nginx:1.27',
  mode: 'REPLICATED',
  replicas: 3,
  spec: {
    name: 'web',
    mode: 'REPLICATED',
    replicas: 3,
    image: 'nginx:1.27',
    hostname: null,
    args: [],
    command: [],
    env: [],
    volumes: [],
    resources: null,
    endpoint: null,
    update: null,
    rollback: null,
  },
  version: 7,
};

const NODE = {
  id: 'node-1',
  name: 'edge-1',
  address: '10.0.0.1:2377',
  state: 'READY',
  role: 'MANAGER',
  availability: 'ACTIVE',
};

const TASK = {
  id: 'task-1',
  name: 'web.1',
  serviceId: 'svc-1',
  nodeId: 'node-1',
  desiredState: 'RUNNING',
  state: 'RUNNING',
};

function seedLists(): void {
  handler = (url) => {
    if (url === '/api/v1/csrf') {
      return Promise.resolve(json({ token: 't1', headerName: 'X-CSRF' }));
    }
    if (url.endsWith('/docker/swarm/nodes')) {
      return Promise.resolve(json([NODE]));
    }
    if (url.endsWith('/docker/swarm/services')) {
      return Promise.resolve(json([SERVICE]));
    }
    if (url.endsWith('/docker/swarm/tasks')) {
      return Promise.resolve(json([TASK]));
    }
    throw new Error(`unrouted fetch: ${url}`);
  };
}

function at(items: HTMLElement[], index: number): HTMLElement {
  const item = items[index];
  if (item === undefined) {
    throw new Error('button not found');
  }
  return item;
}

async function flush(): Promise<void> {
  await act(async () => {
    await Promise.resolve();
  });
}

beforeEach(() => {
  calls.length = 0;
  seedLists();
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
  vi.unstubAllGlobals();
});

describe('the Swarm tab', () => {
  it('renders the three manager lists', async () => {
    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <SwarmPane agent={AGENT} />
        </FailureReporterProvider>
      </GrantAll>,
    );

    // The node is named twice on purpose - once by the nodes table and once by the tasks table - so
    // assert both rather than the first hit; a tasks table that stops naming its node must fail here.
    expect(await screen.findAllByText('edge-1')).toHaveLength(2);
    expect(screen.getByText('10.0.0.1:2377')).toBeTruthy();
    expect(screen.getByText('nginx:1.27')).toBeTruthy();
    expect(screen.getByText('web.1')).toBeTruthy();
    expect(screen.getByText('就绪')).toBeTruthy();
    expect(screen.getAllByText('RUNNING').length).toBeGreaterThan(0);
  });

  it('keeps a refused node list beside its table and re-reads on retry', async () => {
    let nodeReads = 0;
    handler = (url) => {
      if (url === '/api/v1/csrf') {
        return Promise.resolve(json({ token: 't1', headerName: 'X-CSRF' }));
      }
      if (url.endsWith('/docker/swarm/nodes')) {
        nodeReads += 1;
        return Promise.resolve(
          nodeReads === 1 ? json({ error: 'boom', code: 'INTERNAL_ERROR' }, 503) : json([NODE]),
        );
      }
      if (url.endsWith('/docker/swarm/services')) {
        return Promise.resolve(json([SERVICE]));
      }
      if (url.endsWith('/docker/swarm/tasks')) {
        return Promise.resolve(json([TASK]));
      }
      throw new Error(`unrouted fetch: ${url}`);
    };

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <SwarmPane agent={AGENT} />
        </FailureReporterProvider>
      </GrantAll>,
    );

    // One refused route does not blank the other two: the services table still shows its row, and the
    // tasks table names the same service.
    expect(await screen.findAllByText('web')).toHaveLength(2);
    expect(screen.getByText('nginx:1.27')).toBeTruthy();
    await waitFor(() => expect(document.querySelector('.lp-inline-failures')).not.toBeNull());

    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));

    expect(await screen.findByText('10.0.0.1:2377')).toBeTruthy();
    expect(nodeReads).toBeGreaterThan(1);
  });

  it('requires the service name before removing it and posts that echo', async () => {
    handler = (url, init) => {
      const method = init?.method ?? 'GET';
      if (url === '/api/v1/csrf') {
        return Promise.resolve(json({ token: 't1', headerName: 'X-CSRF' }));
      }
      if (url.endsWith('/docker/swarm/nodes')) {
        return Promise.resolve(json([NODE]));
      }
      if (url.endsWith('/docker/swarm/services')) {
        return Promise.resolve(json([SERVICE]));
      }
      if (url.endsWith('/docker/swarm/tasks')) {
        return Promise.resolve(json([TASK]));
      }
      if (method === 'POST' && url.endsWith('/services/svc-1/remove')) {
        return Promise.resolve(empty());
      }
      throw new Error(`unrouted fetch: ${url}`);
    };

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <SwarmPane agent={AGENT} />
        </FailureReporterProvider>
      </GrantAll>,
    );
    expect(await screen.findAllByText('web')).toHaveLength(2);

    fireEvent.click(at(screen.getAllByRole('button', { name: /删\s*除/ }), 1));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByPlaceholderText('web'), { target: { value: 'web' } });
    await flush();
    fireEvent.click(within(dialog).getByRole('button', { name: /删\s*除/ }));
    await flush();

    const posted = calls.find((call) => call.url.endsWith('/services/svc-1/remove'));
    expect(posted?.body).toEqual({ confirmName: 'web' });
  });

  it('carries the explicit confirmation when initialising a cluster', async () => {
    handler = (url, init) => {
      const method = init?.method ?? 'GET';
      if (url === '/api/v1/csrf') {
        return Promise.resolve(json({ token: 't1', headerName: 'X-CSRF' }));
      }
      if (url.endsWith('/docker/swarm/nodes')) {
        return Promise.resolve(json([NODE]));
      }
      if (url.endsWith('/docker/swarm/services')) {
        return Promise.resolve(json([SERVICE]));
      }
      if (url.endsWith('/docker/swarm/tasks')) {
        return Promise.resolve(json([TASK]));
      }
      if (method === 'POST' && url.endsWith('/docker/swarm/init')) {
        return Promise.resolve(empty());
      }
      throw new Error(`unrouted fetch: ${url}`);
    };

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <SwarmPane agent={AGENT} />
        </FailureReporterProvider>
      </GrantAll>,
    );
    expect(await screen.findAllByText('edge-1')).toHaveLength(2);

    fireEvent.click(screen.getByRole('button', { name: /初始化\s*集群/ }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.click(at(within(dialog).getAllByRole('switch'), 0));
    await flush();
    fireEvent.click(within(dialog).getByRole('button', { name: /保\s*存/ }));
    await flush();

    const posted = calls.find((call) => call.url.endsWith('/docker/swarm/init'));
    expect(posted?.body).toMatchObject({ confirmInit: true });
  });

  it('streams a service log into the drawer and shows its terminal sentence', async () => {
    handler = (url) => {
      if (url === '/api/v1/csrf') {
        return Promise.resolve(json({ token: 't1', headerName: 'X-CSRF' }));
      }
      if (url.endsWith('/docker/swarm/nodes')) {
        return Promise.resolve(json([NODE]));
      }
      if (url.endsWith('/docker/swarm/services')) {
        return Promise.resolve(json([SERVICE]));
      }
      if (url.endsWith('/docker/swarm/tasks')) {
        return Promise.resolve(json([TASK]));
      }
      if (url.includes('/services/svc-1/logs')) {
        return Promise.resolve(ndjson([{ text: 'first line\n' }, { closed: 'COMPLETED' }]));
      }
      throw new Error(`unrouted fetch: ${url}`);
    };

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <SwarmPane agent={AGENT} />
        </FailureReporterProvider>
      </GrantAll>,
    );
    expect(await screen.findAllByText('web')).toHaveLength(2);

    fireEvent.click(at(screen.getAllByRole('button', { name: /日\s*志/ }), 0));
    await screen.findByText('first line', { exact: false });
    await screen.findByText(/已结束|COMPLETED/, { exact: false });
  });
});
