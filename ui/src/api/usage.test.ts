// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { afterEach, describe, expect, it, vi } from 'vitest';
import { readUsage } from './usage';

const VIEW = {
  current: { agents: 2, scripts: 3, builds: 4, transfers: 5, alerts: 6 },
  timeline: [{ day: '2026-11-25', builds: 1, transfers: 2, alerts: 3 }],
};

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('the usage read', () => {
  it('carries the requested window in the path and returns the document', async () => {
    const fetchMock = vi.fn(
      async (_url: string) => new Response(JSON.stringify(VIEW), { status: 200 }),
    );
    vi.stubGlobal('fetch', fetchMock);

    expect(await readUsage(7)).toEqual(VIEW);
    expect(fetchMock.mock.calls[0]?.[0]).toBe('/api/v1/ops/usage?days=7');
    expect(await readUsage()).toEqual(VIEW);
    expect(fetchMock.mock.calls[1]?.[0]).toBe('/api/v1/ops/usage?days=30');
  });

  it('reports a refused read instead of an empty usage', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(
        async () =>
          new Response(JSON.stringify({ error: '拒绝', code: 'FORBIDDEN' }), { status: 403 }),
      ),
    );

    const answer = await readUsage();
    expect(answer).toMatchObject({ kind: 'forbidden', code: 'FORBIDDEN' });
  });

  it('reports a proxy document that is not JSON as unreachable', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => new Response('<html>shell</html>', { status: 200 })),
    );

    expect(await readUsage()).toMatchObject({ kind: 'unreachable', code: null });
  });

  it('reports a transport rejection as unreachable', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => {
        throw new TypeError('Failed to fetch');
      }),
    );

    expect(await readUsage()).toMatchObject({ kind: 'unreachable', code: null });
  });
});
