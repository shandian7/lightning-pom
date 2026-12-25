// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { afterEach, describe, expect, it, vi } from 'vitest';
import { deleteAgentLabel, listAgentLabels, setAgentLabel } from './agentLabels';

const LABEL = {
  agentId: 'a-1',
  key: 'owner',
  value: 'ops',
  updatedAtEpochMillis: 1_700_000_000_000,
};

function csrf() {
  return new Response(JSON.stringify({ token: 't1', headerName: 'X-CSRF' }), { status: 200 });
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('agent label reads and writes', () => {
  it('lists labels and refuses a non-200 list with a Failure', async () => {
    const ok = vi.fn(async () => new Response(JSON.stringify([LABEL]), { status: 200 }));
    vi.stubGlobal('fetch', ok);
    expect(await listAgentLabels()).toEqual([LABEL]);

    vi.stubGlobal(
      'fetch',
      vi.fn(
        async () =>
          new Response(JSON.stringify({ error: '拒绝', code: 'FORBIDDEN' }), { status: 403 }),
      ),
    );
    expect(await listAgentLabels()).toMatchObject({ kind: 'forbidden', code: 'FORBIDDEN' });
  });

  it('takes CSRF before a write, encodes the key and sends only the value', async () => {
    const calls: Array<[string, RequestInit | undefined]> = [];
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push([url, init]);
        if (url === '/api/v1/csrf') {
          return csrf();
        }
        return new Response(JSON.stringify(LABEL), { status: 200 });
      }),
    );

    expect(await setAgentLabel('a-1', 'team/ops', 'ops')).toEqual(LABEL);
    expect(calls[0]?.[0]).toBe('/api/v1/csrf');
    expect(calls[1]?.[0]).toBe('/api/v1/agents/a-1/labels/team%2Fops');
    expect(calls[1]?.[1]?.method).toBe('PUT');
    expect(calls[1]?.[1]?.headers).toMatchObject({ 'X-CSRF': 't1' });
    expect(JSON.parse(String(calls[1]?.[1]?.body))).toEqual({ value: 'ops' });
  });

  it('reports a refused set instead of returning a label', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        if (url === '/api/v1/csrf') {
          return csrf();
        }
        return new Response(JSON.stringify({ error: '拒绝', code: 'FORBIDDEN' }), { status: 403 });
      }),
    );

    expect(await setAgentLabel('a-1', 'owner', 'ops')).toMatchObject({
      kind: 'forbidden',
      code: 'FORBIDDEN',
    });
  });

  it('accepts only 204 from a delete', async () => {
    let status = 204;
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        if (url === '/api/v1/csrf') {
          return csrf();
        }
        return new Response(null, { status });
      }),
    );

    expect(await deleteAgentLabel('a-1', 'owner')).toBe(true);
    status = 409;
    expect(await deleteAgentLabel('a-1', 'owner')).toMatchObject({ kind: 'unknown' });
  });
});
