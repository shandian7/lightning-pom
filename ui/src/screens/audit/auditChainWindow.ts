// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { AuditEntry } from '../../api/api';
import type { ChainMode, WindowSnapshot } from './chainReading';

/** The audit window's rows and the verdict flags read alongside them. */
export interface ChainWindow {
  entries: AuditEntry[] | null;
  intact: boolean;
  brokenAtSeq: number | null;
  hasOlder: boolean;
  possiblyMore: boolean;
  unread: boolean;
}

export const EMPTY_WINDOW: ChainWindow = {
  entries: null,
  intact: true,
  brokenAtSeq: null,
  hasOlder: false,
  possiblyMore: false,
  unread: false,
};

/**
 * Merges a freshly read tail page into the rows already on screen. A refresh re-reads the window's own
 * page and must not discard the older pages the operator asked for; the functional form lets whichever
 * answer lands last compose with the other instead of overwriting it.
 */
export function mergeTail(current: AuditEntry[] | null, fresh: AuditEntry[]): AuditEntry[] {
  if (current === null) return fresh;
  if (fresh.length === 0) return current;
  const oldestFresh = Math.min(...fresh.map((row) => row.seq));
  return [...fresh, ...current.filter((row) => row.seq < oldestFresh)];
}

/** Appends an older page below the rows already held, dropping rows at or above the current floor. */
export function appendOlder(current: AuditEntry[] | null, older: AuditEntry[]): AuditEntry[] {
  if (current === null) return older;
  const floor = current.reduce((min, row) => Math.min(min, row.seq), Number.MAX_SAFE_INTEGER);
  return [...current, ...older.filter((row) => row.seq < floor)];
}

/** Appends a newer page above the rows already held, keeping only rows beyond the cursor. */
export function appendNewer(
  current: AuditEntry[] | null,
  newer: AuditEntry[],
  cursor: number,
): AuditEntry[] {
  if (current === null) return newer;
  return [...current, ...newer.filter((row) => row.seq > cursor)];
}

/** Snapshot of what is on screen, used by "back" after a jump; null when no window has loaded. */
export function snapshotOf(
  window: ChainWindow,
  mode: ChainMode,
  tailAnchor: number | null,
  headStart: number,
): WindowSnapshot | null {
  if (window.entries === null) return null;
  return {
    mode,
    entries: window.entries,
    intact: window.intact,
    brokenAtSeq: window.brokenAtSeq,
    hasOlder: window.hasOlder,
    possiblyMore: window.possiblyMore,
    unread: window.unread,
    tailAnchor,
    headStart,
  };
}

/** Restores the window fields a snapshot captured. */
export function windowOfSnapshot(snapshot: WindowSnapshot): ChainWindow {
  return {
    entries: snapshot.entries,
    intact: snapshot.intact,
    brokenAtSeq: snapshot.brokenAtSeq,
    hasOlder: snapshot.hasOlder,
    possiblyMore: snapshot.possiblyMore,
    unread: snapshot.unread,
  };
}
