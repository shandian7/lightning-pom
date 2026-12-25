// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { DockerCard } from './DockerCard';
import { ClusterDialog } from './SwarmClusterDialog';
import { ServiceEditor } from './SwarmServiceEditor';
import { SwarmPane } from './SwarmPane';
import { GrantAll } from '../../../test/permissions';
import type { ReactNode } from 'react';
import type { Reporter } from '../../../components/FailureAlert';
import { FailureReporterProvider } from '../../../components/FailureReporter';
import type { SwarmNodeView, SwarmServiceView } from '../../../api/api';

/**
 * The destructive half of the Docker console. The lifecycle writes are the backend's own verbs and the
 * console only names them; a mistaken URL is a write the operator did not ask for, so each case reads the
 * route that actually left. The image delete is the one place `force` travels, the Swarm node remove and the
 * cluster leave are the ones that carry a server-side echo, and the service editor is the only place a spec
 * (replicas included) is rebuilt from the row's readback.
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

const CONTAINER_ID = 'c1aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa';
const NODE_ID = 'node-1';
const SERVICE_ID = 'svc-1';

const NODE: SwarmNodeView = {
  id: NODE_ID,
  name: 'edge-1',
  address: '10.0.0.1:2377',
  state: 'READY',
  role: 'MANAGER',
  availability: 'ACTIVE',
};

const SPEC = {
  name: 'web',
  mode: 'REPLICATED' as const,
  replicas: 3,
  image: 'nginx:1.27',
  hostname: null,
  args: [] as string[],
  command: [] as string[],
  env: [] as string[],
  volumes: [],
  resources: null,
  endpoint: null,
  update: null,
  rollback: null,
};

const SERVICE: SwarmServiceView = {
  id: SERVICE_ID,
  name: 'web',
  image: 'nginx:1.27',
  mode: 'REPLICATED',
  replicas: 3,
  spec: SPEC,
  version: 7,
};

const write = vi.fn();
const report: Reporter = () => write;

function WithReport({ children }: { children: ReactNode }) {
  return <FailureReporterProvider report={report}>{children}</FailureReporterProvider>;
}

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

function containers(state: string): Response {
  return json([
    { id: CONTAINER_ID, name: 'web', image: 'nginx:1.27', state, status: 'Up 2 minutes' },
  ]);
}

function images(): Response {
  return json([
    {
      id: 'i-1',
      repoTags: ['nginx:1.27'],
      sizeBytes: 187_000_000,
      createdEpochSeconds: 1_700_000_000,
    },
  ]);
}

/** The read routes a pane mounts with. */
function readRoutes(url: string, method: string): Response {
  if (url.endsWith('/docker/containers')) {
    return containers('running');
  }
  if (url.endsWith('/docker/images')) {
    return images();
  }
  if (url.endsWith('/docker/swarm/nodes')) {
    return json([NODE]);
  }
  if (url.endsWith('/docker/swarm/services')) {
    return json([SERVICE]);
  }
  if (url.endsWith('/docker/swarm/tasks')) {
    return json([]);
  }
  if (url.startsWith('/api/v1/docker-registries')) {
    return json({ records: [], total: 0, size: 200, current: 1, pages: 0 });
  }
  throw new Error(`unrouted read: ${method} ${url}`);
}

/**
 * The CSRF handshake every write makes: `post`/`write` take a token first, then the write itself. The
 * `writes` predicate says which routes answer 204 (or the create's 200); everything else is a read.
 */
function route(writes: (url: string, method: string) => Response | null): void {
  handler = (url, init) => {
    const method = init?.method ?? 'GET';
    if (url === '/api/v1/csrf' && method === 'GET') {
      return Promise.resolve(json({ token: 't1', headerName: 'X-CSRF' }));
    }
    const written = writes(url, method);
    if (written !== null) {
      return Promise.resolve(written);
    }
    return Promise.resolve(readRoutes(url, method));
  };
}

async function flush(): Promise<void> {
  await act(async () => {
    await Promise.resolve();
  });
}

/** The row's action cell holds several buttons; index it by role+name. */
function rowButton(name: RegExp, index = 0): HTMLElement {
  const button = screen.getAllByRole('button', { name })[index];
  if (button === undefined) {
    throw new Error(`button not found: ${String(name)}`);
  }
  return button;
}

/**
 * The confirm of the newest open Popconfirm. A popover that has just been confirmed keeps its DOM through
 * the closing animation, so matching the first `.ant-popconfirm` would click the previous row's overlay.
 */
async function confirmPopconfirm(): Promise<void> {
  const pop = await waitFor(() => {
    const all = document.querySelectorAll<HTMLElement>('.ant-popconfirm');
    expect(all.length).toBeGreaterThan(0);
    return all[all.length - 1] as HTMLElement;
  });
  fireEvent.click(within(pop).getByRole('button', { name: /确\s*认/ }));
  await flush();
}

beforeEach(() => {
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
  vi.unstubAllGlobals();
});

describe('the container lifecycle writes', () => {
  it('posts pause, restart and remove to the container route', async () => {
    route((url, method) => {
      if (method === 'POST' && url.includes('/docker/containers/')) {
        return empty();
      }
      return null;
    });
    render(
      <GrantAll>
        <WithReport>
          <DockerCard agent={AGENT} />
        </WithReport>
      </GrantAll>,
    );
    await screen.findByText('web');

    // Each write disables the row while it is in flight; the next click waits for the previous
    // request to have landed, which is also the observable that the busy state has cleared.
    fireEvent.click(rowButton(/暂\s*停/));
    await confirmPopconfirm();
    await waitFor(() =>
      expect(
        calls.find((call) => call.url.endsWith(`/docker/containers/${CONTAINER_ID}/pause`)),
      ).toBeDefined(),
    );
    await flush();
    fireEvent.click(rowButton(/重\s*启/));
    await confirmPopconfirm();
    await waitFor(() =>
      expect(
        calls.find((call) => call.url.endsWith(`/docker/containers/${CONTAINER_ID}/restart`)),
      ).toBeDefined(),
    );
    await flush();
    fireEvent.click(rowButton(/删\s*除/));
    await confirmPopconfirm();

    const pause = calls.find((call) =>
      call.url.endsWith(`/docker/containers/${CONTAINER_ID}/pause`),
    );
    expect(pause?.method).toBe('POST');
    const restart = calls.find((call) =>
      call.url.endsWith(`/docker/containers/${CONTAINER_ID}/restart`),
    );
    expect(restart?.method).toBe('POST');
    const remove = calls.find((call) =>
      call.url.endsWith(`/docker/containers/${CONTAINER_ID}/remove`),
    );
    expect(remove?.method).toBe('POST');
    // `force` stays off unless the operator asks: no query, and no body, on a lifecycle write.
    expect(remove?.url).not.toContain('force=true');
    expect(remove?.body).toBeUndefined();
  });

  it('offers unpause on a paused row and posts it', async () => {
    handler = (url, init) => {
      const method = init?.method ?? 'GET';
      if (url === '/api/v1/csrf' && method === 'GET') {
        return Promise.resolve(json({ token: 't1', headerName: 'X-CSRF' }));
      }
      if (url.endsWith('/docker/containers')) {
        return Promise.resolve(containers('paused'));
      }
      if (method === 'POST' && url.includes('/docker/containers/')) {
        return Promise.resolve(empty());
      }
      return Promise.resolve(readRoutes(url, method));
    };
    render(
      <GrantAll>
        <WithReport>
          <DockerCard agent={AGENT} />
        </WithReport>
      </GrantAll>,
    );
    await screen.findByText('paused');

    fireEvent.click(rowButton(/恢\s*复/));
    await flush();

    const unpause = calls.find((call) =>
      call.url.endsWith(`/docker/containers/${CONTAINER_ID}/unpause`),
    );
    expect(unpause?.method).toBe('POST');
  });
});

describe('the image delete', () => {
  it('posts the image reference and force to the remove route', async () => {
    route((url, method) => {
      if (method === 'POST' && url.endsWith('/docker/images/remove')) {
        return empty();
      }
      return null;
    });
    render(
      <GrantAll>
        <WithReport>
          <DockerCard agent={AGENT} />
        </WithReport>
      </GrantAll>,
    );
    fireEvent.click(screen.getByRole('tab', { name: '镜像' }));
    await waitFor(() => expect(document.body.textContent ?? '').toContain('nginx'));
    const removeButton = await screen.findByRole('button', { name: /删\s*除/ });
    fireEvent.click(removeButton);
    const confirm = await screen.findByRole('button', { name: /确\s*认/ });
    fireEvent.click(confirm);
    await flush();

    const remove = calls.find((call) => call.url.endsWith('/docker/images/remove'));
    expect(remove?.method).toBe('POST');
    // The pane deletes with force off: a referenced image is the engine's to refuse, not ours to override.
    expect(remove?.body).toEqual({ image: 'nginx:1.27', force: false });
  });
});

describe('the Swarm cluster writes', () => {
  it('does not mount an unconnected form while no cluster action is open', async () => {
    const error = vi.spyOn(console, 'error').mockImplementation(() => {});
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    route(() => null);
    render(
      <GrantAll>
        <WithReport>
          <SwarmPane agent={AGENT} />
        </WithReport>
      </GrantAll>,
    );
    await screen.findByText('edge-1');

    const messages = [...error.mock.calls, ...warn.mock.calls].flat().join('\n');
    expect(messages).not.toContain('useForm');
    expect(messages).not.toContain('not connected to any Form');
    error.mockRestore();
    warn.mockRestore();
  });

  it('carries the typed node id when removing a node', async () => {
    route((url, method) => {
      if (method === 'POST' && url.endsWith(`/docker/swarm/nodes/${NODE_ID}/remove`)) {
        return empty();
      }
      return null;
    });
    render(
      <GrantAll>
        <WithReport>
          <SwarmPane agent={AGENT} />
        </WithReport>
      </GrantAll>,
    );
    await screen.findByText('edge-1');

    // The node row's remove button is the first 删除 in the Swarm pane.
    fireEvent.click(rowButton(/删\s*除/));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByPlaceholderText(NODE_ID), { target: { value: NODE_ID } });
    await flush();
    fireEvent.click(within(dialog).getByRole('button', { name: /删\s*除/ }));
    await flush();

    const remove = calls.find((call) => call.url.endsWith(`/docker/swarm/nodes/${NODE_ID}/remove`));
    expect(remove?.method).toBe('POST');
    expect(remove?.body).toEqual({ confirmNodeId: NODE_ID });
  });

  it('carries the swarm id echo and the force switch when leaving a cluster', async () => {
    route((url, method) => {
      if (method === 'POST' && url.endsWith('/docker/swarm/leave')) {
        return empty();
      }
      return null;
    });
    render(
      <GrantAll>
        <WithReport>
          <ClusterDialog agent={AGENT} action="leave" onClose={() => {}} />
        </WithReport>
      </GrantAll>,
    );
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(within(dialog).getByRole('textbox'), { target: { value: 'swarm-abc' } });
    fireEvent.click(within(dialog).getByRole('switch'));
    await flush();
    fireEvent.click(within(dialog).getByRole('button', { name: /保\s*存/ }));
    await flush();

    const leave = calls.find((call) => call.url.endsWith('/docker/swarm/leave'));
    expect(leave?.method).toBe('POST');
    expect(leave?.body).toEqual({ confirmSwarmId: 'swarm-abc', force: true });
  });
});

describe('the service editor', () => {
  it('saves an edit as a PUT carrying the engine version and the edited replicas', async () => {
    const onSaved = vi.fn();
    route((url, method) => {
      if (method === 'PUT' && url.endsWith(`/docker/swarm/services/${SERVICE_ID}`)) {
        return json({ id: SERVICE_ID, created: false });
      }
      return null;
    });
    render(
      <GrantAll>
        <WithReport>
          <ServiceEditor
            agent={AGENT}
            open
            editing={SERVICE}
            onClose={() => {}}
            onSaved={onSaved}
          />
        </WithReport>
      </GrantAll>,
    );

    // The drawer read the row's spec into the form; only the replica count is changed here.
    const replicas = await screen.findByDisplayValue('3');
    fireEvent.change(replicas, { target: { value: '5' } });
    await flush();
    fireEvent.click(screen.getByRole('button', { name: /保\s*存/ }));
    await waitFor(() => expect(onSaved).toHaveBeenCalledWith());

    const put = calls.find(
      (call) => call.method === 'PUT' && call.url.endsWith(`/docker/swarm/services/${SERVICE_ID}`),
    );
    expect(put).toBeDefined();
    const body = put?.body as { version: number; spec: { replicas: number; name: string } };
    // Optimistic concurrency: the version the row was read at rides the write.
    expect(body.version).toBe(7);
    expect(body.spec.replicas).toBe(5);
    // The readback's own groups are carried through, not rebuilt.
    expect(body.spec.name).toBe('web');
  });

  it('keeps the edited spec open with a local error after a refused save', async () => {
    route((url, method) => {
      if (method === 'PUT' && url.endsWith(`/docker/swarm/services/${SERVICE_ID}`)) {
        return json({ error: 'version moved', code: 'CONFLICT' }, 409);
      }
      return null;
    });
    const onClose = vi.fn();
    render(
      <GrantAll>
        <WithReport>
          <ServiceEditor
            agent={AGENT}
            open
            editing={SERVICE}
            onClose={onClose}
            onSaved={() => {}}
          />
        </WithReport>
      </GrantAll>,
    );

    const replicas = await screen.findByDisplayValue('3');
    fireEvent.change(replicas, { target: { value: '5' } });
    fireEvent.click(screen.getByRole('button', { name: /保\s*存/ }));

    expect(await screen.findByText('这个对象在你读取之后被人改过，刷新后再试')).toBeTruthy();
    expect(screen.getByDisplayValue('5')).toBeTruthy();
    expect(onClose).not.toHaveBeenCalled();
  });

  it('asks before discarding a dirty service draft', async () => {
    route(() => null);
    const onClose = vi.fn();
    render(
      <GrantAll>
        <WithReport>
          <ServiceEditor
            agent={AGENT}
            open
            editing={SERVICE}
            onClose={onClose}
            onSaved={() => {}}
          />
        </WithReport>
      </GrantAll>,
    );

    const replicas = await screen.findByDisplayValue('3');
    fireEvent.change(replicas, { target: { value: '5' } });
    await flush();
    fireEvent.click(screen.getByRole('button', { name: /取\s*消/ }));
    expect((await screen.findAllByText('这份编辑还没有保存')).length).toBeGreaterThan(0);
    expect(onClose).not.toHaveBeenCalled();

    fireEvent.click(await screen.findByRole('button', { name: '丢弃修改' }));
    await waitFor(() => expect(onClose).toHaveBeenCalledTimes(1));
  });

  it('creates a service as a POST with version 0', async () => {
    const onSaved = vi.fn();
    route((url, method) => {
      if (method === 'POST' && url.endsWith('/docker/swarm/services')) {
        return json({ id: 'svc-new', created: true });
      }
      return null;
    });
    render(
      <GrantAll>
        <WithReport>
          <ServiceEditor agent={AGENT} open editing={null} onClose={() => {}} onSaved={onSaved} />
        </WithReport>
      </GrantAll>,
    );

    // A create starts empty; the two required fields are filled and saved.
    const name = await screen.findByLabelText('名称');
    fireEvent.change(name, { target: { value: 'api' } });
    const image = screen.getByPlaceholderText('nginx:1.27');
    fireEvent.change(image, { target: { value: 'nginx:1.28' } });
    await flush();
    fireEvent.click(screen.getByRole('button', { name: /保\s*存/ }));
    await waitFor(() => expect(onSaved).toHaveBeenCalledWith());

    const post = calls.find(
      (call) => call.method === 'POST' && call.url.endsWith('/docker/swarm/services'),
    );
    expect(post).toBeDefined();
    const body = post?.body as { version: number; spec: { name: string } };
    expect(body.version).toBe(0);
    expect(body.spec.name).toBe('api');
  });
});
