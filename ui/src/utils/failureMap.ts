// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { Failure } from '../api/api';

/** Returns the failure map without one key, keeping the same reference when the key was already absent. */
export function withoutFailure<K extends string>(
  current: Partial<Record<K, Failure>>,
  key: K,
): Partial<Record<K, Failure>> {
  if (current[key] === undefined) return current;
  const next = { ...current };
  delete next[key];
  return next;
}

/**
 * Applies freshly read slots to a failure map: a failure sets its key, null/undefined clears it, and any
 * key not named keeps its previous value.
 */
export function withFailures<K extends string>(
  current: Partial<Record<K, Failure>>,
  failures: Partial<Record<K, Failure | null>>,
): Partial<Record<K, Failure>> {
  const next = { ...current };
  for (const key of Object.keys(failures) as K[]) {
    const failure = failures[key];
    if (failure === null || failure === undefined) {
      delete next[key];
    } else {
      next[key] = failure;
    }
  }
  return next;
}
