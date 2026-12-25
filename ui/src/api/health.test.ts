// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { afterEach, describe, expect, it, vi } from 'vitest';
import { HEALTH_PATH, probeHealth } from './health';

/**
 * The probe is the console's only anonymous read, and every branch of it has to answer the same way: a
 * platform that is not certain it is up is not up. These cases are the four shapes an answer can take when a
 * process is restarting - nothing listening, a non-200, a health document that says DOWN, and the door that
 * answers with something that is not the health document at all.
 */

afterEach(() => {
  vi.unstubAllGlobals();
});

function answer(body: unknown, init?: ResponseInit) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => new Response(JSON.stringify(body), { status: 200, ...init })),
  );
}

describe('the health probe', () => {
  it('asks the one anonymous management route', async () => {
    answer({ status: 'UP' });
    await probeHealth();
    expect(vi.mocked(fetch).mock.calls.at(0)?.at(0)).toBe(HEALTH_PATH);
    expect(HEALTH_PATH).toBe('/actuator/health');
  });

  it('is true only for a platform that calls itself UP', async () => {
    answer({ status: 'UP' });
    expect(await probeHealth()).toBe(true);

    answer({ status: 'DOWN' });
    expect(await probeHealth()).toBe(false);

    answer({ status: 'OUT_OF_SERVICE' });
    expect(await probeHealth()).toBe(false);
  });

  it('is false for a status that is not 200, whatever the body says', async () => {
    answer({ status: 'UP' }, { status: 503 });
    expect(await probeHealth()).toBe(false);
  });

  it('is false when nothing answers, when the answer is late, and when it is not the health document', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => {
        throw new TypeError('Failed to fetch');
      }),
    );
    expect(await probeHealth()).toBe(false);

    vi.stubGlobal(
      'fetch',
      vi.fn(
        (_path: string, init?: RequestInit) =>
          new Promise<Response>((_resolve, reject) => {
            init?.signal?.addEventListener('abort', () => reject(new Error('aborted')));
          }),
      ),
    );
    expect(await probeHealth(10)).toBe(false);

    vi.stubGlobal(
      'fetch',
      vi.fn(async () => new Response('<html>the shell</html>', { status: 200 })),
    );
    expect(await probeHealth()).toBe(false);
  });
});
