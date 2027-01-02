// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  createMonitorItem,
  deleteMonitorItem,
  listMonitorChecks,
  listMonitorItems,
  listMonitorNotifications,
  updateMonitorItem,
  type MonitorItemView,
} from './monitoring';

const ITEM: MonitorItemView = {
  id: 'item-1',
  name: 'site',
  spec: {
    kind: 'HTTP',
    target: 'https://example.com/health',
    metric: null,
    threshold: null,
    intervalMinutes: 5,
    repeatMinutes: 30,
  },
  enabled: true,
  state: {
    status: 'UP',
    lastCheckedAtEpochMillis: 7,
    lastDetail: 'HTTP 200，耗时 12 ms',
    lastNotifiedAtEpochMillis: null,
    nextCheckAtEpochMillis: 8,
  },
  channelIds: ['channel-1'],
  createdBy: 'operator',
  createdAtEpochMillis: 1,
  updatedBy: 'operator',
  updatedAtEpochMillis: 2,
};

const BODY = {
  name: 'site',
  kind: 'HTTP',
  target: 'https://example.com/health',
  metric: null,
  threshold: null,
  intervalMinutes: 5,
  repeatMinutes: 30,
  enabled: true,
  channelIds: ['channel-1'],
};

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

afterEach(() => {
  vi.unstubAllGlobals();
});

/** A write first fetches the CSRF token; the route under test is the second call. */
function writes(calls: string[]): string[] {
  return calls.filter((line) => !line.endsWith('/api/v1/csrf'));
}

describe('the monitor item reads', () => {
  it('lists items from their own route', async () => {
    const calls: string[] = [];
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        calls.push(url);
        return json({ records: [ITEM] });
      }),
    );

    expect(await listMonitorItems()).toEqual([ITEM]);
    expect(calls).toEqual(['/api/v1/monitor-items']);
  });

  it('reads the check history and notification log with their own limits', async () => {
    const calls: string[] = [];
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        calls.push(url);
        return json({ records: [] });
      }),
    );

    expect(await listMonitorChecks('item-1', 50)).toEqual([]);
    expect(await listMonitorNotifications('item-1')).toEqual([]);
    expect(calls).toEqual([
      '/api/v1/monitor-items/item-1/checks?limit=50',
      '/api/v1/monitor-items/item-1/notifications?limit=50',
    ]);
  });

  it('turns a refused answer into a failure rather than throwing', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => json({ error: 'no such route' }, 404)),
    );
    const answer = await listMonitorItems();
    expect(answer).not.toEqual([]);
    expect(answer).toHaveProperty('kind');
  });

  it('surfaces an unparseable answer as a failure', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(
        async () =>
          new Response('not json', { status: 200, headers: { 'Content-Type': 'text/plain' } }),
      ),
    );
    const answer = await listMonitorItems();
    expect(answer).toHaveProperty('kind');
  });
});

describe('the monitor item writes', () => {
  it('creates an item and returns the stored view', async () => {
    const calls: string[] = [];
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push(`${init?.method ?? 'GET'} ${url}`);
        if (url === '/api/v1/csrf') {
          return json({ token: 't', headerName: 'X-CSRF-TOKEN', parameterName: '_csrf' });
        }
        return json(ITEM, 201);
      }),
    );

    expect(await createMonitorItem(BODY)).toEqual(ITEM);
    expect(writes(calls)).toEqual(['POST /api/v1/monitor-items']);
  });

  it('updates the whole row in place', async () => {
    const calls: string[] = [];
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push(`${init?.method ?? 'GET'} ${url}`);
        if (url === '/api/v1/csrf') {
          return json({ token: 't', headerName: 'X-CSRF-TOKEN', parameterName: '_csrf' });
        }
        return json(ITEM);
      }),
    );

    expect(await updateMonitorItem('item-1', BODY)).toEqual(ITEM);
    expect(writes(calls)).toEqual(['PUT /api/v1/monitor-items/item-1']);
  });

  it('deletes through the no-content route', async () => {
    const calls: string[] = [];
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push(`${init?.method ?? 'GET'} ${url}`);
        if (url === '/api/v1/csrf') {
          return json({ token: 't', headerName: 'X-CSRF-TOKEN', parameterName: '_csrf' });
        }
        return new Response(null, { status: 204 });
      }),
    );

    expect(await deleteMonitorItem('item-1')).toBe(true);
    expect(writes(calls)).toEqual(['DELETE /api/v1/monitor-items/item-1']);
  });

  it('reports a refused write as a failure', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) =>
        url === '/api/v1/csrf'
          ? json({ token: 't', headerName: 'X-CSRF-TOKEN', parameterName: '_csrf' })
          : json({ error: 'bad target' }, 400),
      ),
    );
    const answer = await createMonitorItem(BODY);
    expect(answer).toHaveProperty('kind');
    expect(answer).not.toEqual(ITEM);
  });
});
