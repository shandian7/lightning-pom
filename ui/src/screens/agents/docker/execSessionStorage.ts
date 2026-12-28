// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cancelExec } from '../../../api/api';

/** What survives a pane unmount so the next mount can re-attach to the same exec session. */
export interface StoredExecSession {
  execId: string;
  containerId: string;
  lastSeq: number;
}

function storageKey(agentId: string): string {
  return `lightningpom.exec.${agentId}`;
}

/** Reads the session recorded for an agent, tolerating absent or malformed storage. */
export function readStoredSession(agentId: string): StoredExecSession | null {
  try {
    const raw = window.sessionStorage.getItem(storageKey(agentId));
    if (raw === null) return null;
    const parsed = JSON.parse(raw) as Partial<StoredExecSession>;
    if (typeof parsed.execId !== 'string' || typeof parsed.containerId !== 'string') return null;
    return {
      execId: parsed.execId,
      containerId: parsed.containerId,
      lastSeq: typeof parsed.lastSeq === 'number' ? parsed.lastSeq : 0,
    };
  } catch {
    return null;
  }
}

export function storeExecSession(agentId: string, session: StoredExecSession): void {
  window.sessionStorage.setItem(storageKey(agentId), JSON.stringify(session));
}

export function forgetExecSession(agentId: string): void {
  window.sessionStorage.removeItem(storageKey(agentId));
}

/**
 * Best-effort cancel of the session recorded for an agent. A cancel that does not land is fine: the
 * stored id survives, and the next mount's re-attach is the retry.
 */
export function cancelStoredSession(agentId: string): void {
  const stored = readStoredSession(agentId);
  if (stored !== null && stored.execId.length > 0 && stored.containerId.length > 0) {
    void cancelExec(agentId, stored.containerId, stored.execId);
  }
}
