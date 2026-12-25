// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useSyncExternalStore } from 'react';
import { usePreferenceScope } from '../preferences/PreferenceScope';

/**
 * Per-user, per-tenant table preferences (F13). The settings are UX only - a hidden column or a card view
 * never changes what the server authorizes - but one account's choice must not follow another, so the storage
 * key carries the scope from PreferenceScopeProvider. A module store plus useSyncExternalStore keeps every
 * table with the same id in step, and survives a re-render without re-reading localStorage.
 */
export type TableDensity = 'small' | 'medium' | 'large';
export type TableView = 'table' | 'cards';

export type TablePreferences = {
  density: TableDensity;
  view: TableView;
  /** Column ids the user hid. Empty means all columns visible. */
  hidden: string[];
  /** Full column order after a reorder; empty means "use the declared order". */
  order: string[];
};

export const DEFAULT_TABLE_PREFERENCES: TablePreferences = {
  density: 'small',
  view: 'table',
  hidden: [],
  order: [],
};

type Listener = () => void;

const listeners = new Map<string, Set<Listener>>();
const cache = new Map<string, TablePreferences>();

function scopedKey(scope: string, tableId: string): string {
  return `lightningpom.table.prefs.${scope}.${tableId}`;
}

export function readTablePreferences(key: string): TablePreferences {
  const cached = cache.get(key);
  if (cached !== undefined) {
    return cached;
  }
  try {
    const raw = localStorage.getItem(key);
    const parsed =
      raw === null
        ? DEFAULT_TABLE_PREFERENCES
        : { ...DEFAULT_TABLE_PREFERENCES, ...(JSON.parse(raw) as Partial<TablePreferences>) };
    cache.set(key, parsed);
    return parsed;
  } catch {
    // A refused read keeps the defaults for this render but is not cached: pinning them for the life of
    // the tab meant one transient storage error hid every saved preference until a reload.
    return DEFAULT_TABLE_PREFERENCES;
  }
}

function subscribe(key: string, listener: Listener): () => void {
  let set = listeners.get(key);
  if (set === undefined) {
    set = new Set();
    listeners.set(key, set);
  }
  set.add(listener);
  return () => set?.delete(listener);
}

function write(key: string, prefs: TablePreferences): void {
  cache.set(key, prefs);
  try {
    localStorage.setItem(key, JSON.stringify(prefs));
  } catch {
    // A refused write still applies to this session through the cache.
  }
  listeners.get(key)?.forEach((listener) => {
    listener();
  });
}

// Another tab changing the same preference is a fact this store has to hear: without the storage event the
// module cache kept serving the value read at load, so two open consoles disagreed until one was reloaded.
if (typeof window !== 'undefined') {
  window.addEventListener('storage', (event) => {
    if (event.key === null) {
      // `localStorage.clear()` reports a null key: every cached table is now unknown.
      cache.clear();
      for (const set of listeners.values()) {
        for (const listener of set) {
          listener();
        }
      }
      return;
    }
    if (!event.key.startsWith('lightningpom.table.prefs.')) {
      return;
    }
    cache.delete(event.key);
    listeners.get(event.key)?.forEach((listener) => {
      listener();
    });
  });
}

/** Exposed so a test can start from a clean store without reaching into module internals. */
export function resetTablePreferencesCache(): void {
  cache.clear();
  listeners.clear();
}

/** True only when this user/tenant actually saved a preference; the default must not masquerade as a choice. */
export function hasStoredTablePreferences(
  tableId: string,
  scope: { tenant: string; userId: string },
): boolean {
  try {
    return localStorage.getItem(scopedKey(`${scope.tenant}.${scope.userId}`, tableId)) !== null;
  } catch {
    return false;
  }
}

export function useTablePreferences(tableId: string) {
  const scope = usePreferenceScope();
  const key = scopedKey(`${scope.tenant}.${scope.userId}`, tableId);
  const prefs = useSyncExternalStore(
    useCallback((listener: Listener) => subscribe(key, listener), [key]),
    useCallback(() => readTablePreferences(key), [key]),
  );
  const update = useCallback(
    (patch: Partial<TablePreferences>) => write(key, { ...readTablePreferences(key), ...patch }),
    [key],
  );
  const reset = useCallback(() => write(key, DEFAULT_TABLE_PREFERENCES), [key]);
  return { prefs, update, reset };
}
