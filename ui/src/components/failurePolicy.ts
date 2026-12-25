// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { Failure } from '../api/api';

/**
 * Some refusals are shell decisions, not card-sized problems: a 401 ends the session, an unreachable read
 * starts the reconnect wait, and a password-change refusal moves the console to the rotate screen. Those
 * still travel to the global reporter; everything else can stay beside the data that failed.
 */
export function shouldEscalate(failure: Failure): boolean {
  return (
    failure.kind === 'credentials' ||
    failure.kind === 'unreachable' ||
    failure.code === 'PASSWORD_CHANGE_REQUIRED'
  );
}

export function escalatedFailure(
  failures: ReadonlyArray<Failure | null | undefined>,
): Failure | null {
  return (
    failures.find((failure): failure is Failure => failure != null && shouldEscalate(failure)) ??
    null
  );
}
