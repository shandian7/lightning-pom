// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  createAsset,
  deleteAsset,
  isFailure,
  listAssets,
  probeAsset,
  resetAssetHostKey,
  terminalTicket,
  updateAsset,
} from '../api/api';

/**
 * The asset routes are a write-then-read contract like the rest of the console: a CSRF key first, then
 * the call, and a 204 means success without a body. The secret never appears in a response type, so
 * these tests can only assert it on the way out.
 */

function answered(status: number, body: object): Response {
  return new Response(JSON.stringify(body), { status });
}

function empty(status: number): Response {
  return new Response(null, { status });
}

let fetchMock: ReturnType<typeof vi.fn>;

beforeEach(() => {
  fetchMock = vi.fn();
  vi.stubGlobal('fetch', fetchMock);
});

afterEach(() => {
  vi.unstubAllGlobals();
});

function csrfThen(answer: Response): void {
  fetchMock
    .mockResolvedValueOnce(answered(200, { token: 't1', headerName: 'X-CSRF' }))
    .mockResolvedValueOnce(answer);
}

function writeCall(): [string, RequestInit] {
  const calls = fetchMock.mock.calls as [string, RequestInit][];
  const written = calls[1];
  if (written === undefined) {
    expect.fail('the write must reach fetch after the CSRF read');
  }
  return written;
}

const VIEW = {
  id: 'a-1',
  name: 'edge',
  host: '10.0.0.1',
  port: 22,
  username: 'ops',
  authType: 'PASSWORD',
  hostKeyFingerprint: null,
  remark: null,
  createdAtEpochMillis: Date.parse('2026-11-09T12:00:00Z'),
  updatedAtEpochMillis: Date.parse('2026-11-09T12:00:00Z'),
};

describe('the asset wire shapes', () => {
  it('creates with the password field and reads the view back', async () => {
    csrfThen(answered(201, VIEW));

    const answer = await createAsset({
      name: 'edge',
      host: '10.0.0.1',
      port: 22,
      username: 'ops',
      password: 'hunter2',
    });

    if (isFailure(answer)) {
      expect.fail('a 201 is a successful create');
      return;
    }
    expect(answer.hostKeyFingerprint).toBeNull();
    const [path, init] = writeCall();
    expect(path).toBe('/api/v1/assets');
    expect(init.method).toBe('POST');
    expect(JSON.parse(init.body as string)).toEqual({
      name: 'edge',
      host: '10.0.0.1',
      port: 22,
      username: 'ops',
      password: 'hunter2',
    });
  });

  it('updates with PUT', async () => {
    csrfThen(answered(200, { ...VIEW, port: 2222 }));

    const answer = await updateAsset('a-1', {
      name: 'edge',
      host: '10.0.0.1',
      port: 2222,
      username: 'ops',
    });

    if (isFailure(answer)) {
      expect.fail('a 200 is a successful update');
      return;
    }
    expect(answer.port).toBe(2222);
    const [path, init] = writeCall();
    expect(path).toBe('/api/v1/assets/a-1');
    expect(init.method).toBe('PUT');
    expect(JSON.parse(init.body as string)).toEqual({
      name: 'edge',
      host: '10.0.0.1',
      port: 2222,
      username: 'ops',
    });
  });

  it('deletes with DELETE and treats 204 as success', async () => {
    csrfThen(empty(204));

    expect(await deleteAsset('a-1')).toBe(true);
    expect(writeCall()[1].method).toBe('DELETE');
    expect(writeCall()[0]).toBe('/api/v1/assets/a-1');
  });

  it('probes and reads pinnedNow', async () => {
    csrfThen(answered(200, { hostKeyFingerprint: 'SHA-256:abc', pinnedNow: true }));

    const answer = await probeAsset('a-1');

    if (isFailure(answer)) {
      expect.fail('a 200 is a successful probe');
      return;
    }
    expect(answer.pinnedNow).toBe(true);
    expect(answer.hostKeyFingerprint).toBe('SHA-256:abc');
    expect(writeCall()[0]).toBe('/api/v1/assets/a-1/probe');
  });

  it('resets the host key with a POST that answers 204', async () => {
    csrfThen(empty(204));

    expect(await resetAssetHostKey('a-1')).toBe(true);
    expect(writeCall()[0]).toBe('/api/v1/assets/a-1/host-key/reset');
  });

  it('mints a terminal ticket through a CSRF-protected POST', async () => {
    csrfThen(
      answered(200, {
        ticket: 'one-time-token',
        expiresAtEpochMillis: Date.parse('2026-11-09T12:00:30Z'),
        wsPath: '/api/v1/assets/a-1/terminal',
      }),
    );

    const answer = await terminalTicket('a-1');

    if (isFailure(answer)) {
      expect.fail('a 200 is a successful ticket');
      return;
    }
    expect(answer.wsPath).toBe('/api/v1/assets/a-1/terminal');
    expect(writeCall()[0]).toBe('/api/v1/assets/a-1/terminal-ticket');
    expect(writeCall()[1].method).toBe('POST');
  });

  it('keeps a null fingerprint as the first-contact state', async () => {
    fetchMock.mockResolvedValueOnce(answered(200, { records: [VIEW], truncated: false }));

    const answer = await listAssets();

    if (isFailure(answer)) {
      expect.fail('a 200 is a successful read');
      return;
    }
    expect(answer.records[0]?.hostKeyFingerprint).toBeNull();
  });
});
