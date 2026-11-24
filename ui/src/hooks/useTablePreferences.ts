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
  if (cache.has(key)) {
    return cache.get(key) as TablePreferences;
  }
  try {
    const raw = localStorage.getItem(key);
    if (raw !== null) {
      const parsed = JSON.parse(raw) as Partial<TablePreferences>;
      cache.set(key, { ...DEFAULT_TABLE_PREFERENCES, ...parsed });
      return cache.get(key) as TablePreferences;
    }
  } catch {
    // A browser that refuses storage keeps the defaults for this session.
  }
  cache.set(key, DEFAULT_TABLE_PREFERENCES);
  return DEFAULT_TABLE_PREFERENCES;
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

/** Exposed so a test can start from a clean store without reaching into module internals. */
export function resetTablePreferencesCache(): void {
  cache.clear();
  listeners.clear();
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
