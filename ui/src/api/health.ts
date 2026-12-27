// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * The one question the console asks the platform without a session: are you up yet?
 *
 * <p>`GET /actuator/health` is the only anonymous management route - every other `/actuator/**` path sits
 * behind a session (SecurityConfiguration keeps them there so this one probe stays the whole anonymous
 * surface). That is what makes it the one thing that can answer while the console's own routes are still
 * coming back after a restart.
 *
 * <p>Read with `fetch` rather than with {@link call} on purpose: `call` speaks the console contract's paths
 * and turns a missing answer into a Failure, and this caller needs "no" as a boolean rather than as something
 * to show. `cache: 'no-store'` is the other half of the same point - a 200 remembered from before a restart
 * would end the wait before the platform is actually serving, and the console would refetch straight into
 * another unreachable answer.
 */

import { isFailure, jsonOrFail } from './core';

/** The management route the console probes; exported so the tests name the same path the console asks. */
export const HEALTH_PATH = '/actuator/health';

/**
 * True when the control plane answers and calls itself UP. A degraded process (DOWN, or any status other than
 * 200) is not ready: reconnecting to it would only produce the answer that started the wait.
 */
export async function probeHealth(timeoutMillis = 3_000): Promise<boolean> {
  const signal = timeoutMillis > 0 ? AbortSignal.timeout(timeoutMillis) : undefined;
  try {
    const response = await fetch(HEALTH_PATH, {
      credentials: 'same-origin',
      cache: 'no-store',
      ...(signal === undefined ? {} : { signal }),
    });
    if (!response.ok) {
      return false;
    }
    const body = await jsonOrFail(response);
    if (isFailure(body)) {
      return false;
    }
    const health = body as { status?: unknown };
    return health.status === 'UP';
  } catch {
    // Nothing listening, DNS gone, the probe timed out, or the body was not the health document: all of them
    // answer the one question this function exists to answer.
    return false;
  }
}
