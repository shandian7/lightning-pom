// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { readAuditPage, readOpsWatch } from '../api/api';

/**
 * The two reads the console did not have: the forward page of the audit chain, and the machine-facing
 * watch view. Both are plain GETs, so the shape that matters here is the path and the cursor.
 */

function answered(status: number, body: object): Response {
  return new Response(JSON.stringify(body), { status });
}

let fetchMock: ReturnType<typeof vi.fn>;

beforeEach(() => {
  fetchMock = vi.fn();
  vi.stubGlobal('fetch', fetchMock);
});

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('the audit and watch reads', () => {
  it('reads the chain forward from a real seq and returns the page', async () => {
    fetchMock.mockResolvedValueOnce(
      answered(200, {
        entries: [],
        intact: true,
        brokenAtSeq: null,
        possiblyMore: false,
      }),
    );

    const answer = await readAuditPage(0, 50);

    expect(fetchMock.mock.calls[0]?.[0]).toBe('/api/v1/audit?afterSeq=0&limit=50');
    expect(answer).toMatchObject({ intact: true, possiblyMore: false });
  });

  it('reads the watch view with the same optional ceilings as the summary', async () => {
    fetchMock.mockResolvedValueOnce(
      answered(200, {
        staleMinutes: 15,
        agents: 3,
        revokedAgents: 1,
        staleAgents: 0,
        inFlightTransfers: 2,
        cancelRequestedTransfers: 0,
        stalledInFlightTransfers: 0,
        expiredAbortInstructions: 0,
        auditGaps: 0,
        complete: true,
        judged: true,
        flags: [],
      }),
    );

    const answer = await readOpsWatch(15, 20, 5);

    expect(fetchMock.mock.calls[0]?.[0]).toBe(
      '/api/v1/ops/watch?staleMinutes=15&stalledMax=20&cancelRequestedMax=5',
    );
    expect(answer).toMatchObject({ agents: 3, judged: true });
  });
});
