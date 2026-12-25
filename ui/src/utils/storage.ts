// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/** Read a versioned preference, falling back to the legacy key during migration. */
export function readStoredValue(key: string, legacyKey?: string): string | null {
  if (typeof window === 'undefined') {
    return null;
  }
  try {
    const value = window.localStorage.getItem(key);
    if (value !== null) {
      return value;
    }
    return legacyKey === undefined ? null : window.localStorage.getItem(legacyKey);
  } catch {
    // A browser that refuses storage keeps the in-memory default.
    return null;
  }
}

/** Persist a preference without letting a storage refusal break the interaction. */
export function writeStoredValue(key: string, value: string): void {
  if (typeof window === 'undefined') {
    return;
  }
  try {
    window.localStorage.setItem(key, value);
  } catch {
    // The caller has already applied the value in memory for this session.
  }
}
