// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { BuildReleaseTargetWrite } from '../../api/api';
import type { ReleaseTargetForm } from './ReleaseFormBody';

export const RELEASE_POLL_MILLIS = 1_500;

export const LAST_FORM_KEY = 'lightningpom.release.last';
export const RECENT_TARGETS_KEY = 'lightningpom.release.recent';
export const RECENT_LIMIT = 8;

export type ReleaseForm = {
  targets: ReleaseTargetForm[];
  preScriptId?: string | undefined;
  postScriptId?: string | undefined;
};

export type RecentTarget = {
  targetAgentId: string;
  agentName: string;
  rootId: string;
  path: string;
};

/**
 * A release from history: the targets and scripts that batch used, plus the sentence that says why the
 * form was opened this way. The caller resolves the sentence so the modal never guesses the intent.
 */
export type ReleasePrefill = {
  targets: BuildReleaseTargetWrite[];
  preScriptId?: string | null;
  postScriptId?: string | null;
  notice?: string;
};

/** What the release form needs from the run: its id, and the number the title shows when known. */
export type ReleaseRun = { id: string; buildNo?: number | undefined };

export function readStored<T>(key: string): T | null {
  try {
    const raw = localStorage.getItem(key);
    return raw === null ? null : (JSON.parse(raw) as T);
  } catch {
    return null;
  }
}

export function store(key: string, value: unknown): void {
  try {
    localStorage.setItem(key, JSON.stringify(value));
  } catch {
    // A browser that refuses storage must not refuse the release.
  }
}
