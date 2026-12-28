// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { BuildReleaseTargetWrite, BuildReleaseWrite, Failure } from '../../api/api';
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

/** Values the modal opens with: remembered targets (or the first live agent), and scripts from the prefill or stored form. */
export function releaseFormValues(
  remembered: ReleaseTargetForm[],
  firstAgentId: string | undefined,
  initial: ReleasePrefill | undefined,
  stored: ReleaseForm | null,
): ReleaseForm {
  return {
    targets:
      remembered.length > 0
        ? remembered
        : firstAgentId === undefined
          ? []
          : [{ targetAgentId: firstAgentId, rootId: 'files', path: '' }],
    preScriptId: initial === undefined ? stored?.preScriptId : (initial.preScriptId ?? undefined),
    postScriptId:
      initial === undefined ? stored?.postScriptId : (initial.postScriptId ?? undefined),
  };
}

/** The write the form submits, or null when two target rows name the same agent/root/path. */
export function releaseRequestOf(values: ReleaseForm): BuildReleaseWrite | null {
  const targets = (values.targets ?? []).filter(
    (target) => target.targetAgentId && target.rootId && target.path,
  );
  const keys = targets.map(
    (target) => `${target.targetAgentId}\u0000${target.rootId}\u0000${target.path}`,
  );
  if (new Set(keys).size !== keys.length) return null;
  return {
    targets: targets.map((target) => ({
      targetAgentId: target.targetAgentId,
      rootId: target.rootId,
      path: target.path,
      replaceExisting: target.replaceExisting === true,
    })),
    ...(values.preScriptId === undefined ? {} : { preScriptId: values.preScriptId }),
    ...(values.postScriptId === undefined ? {} : { postScriptId: values.postScriptId }),
  };
}

/** Moves the submitted targets to the front of the recent list, keeping first occurrences up to the limit. */
export function mergeRecent(used: RecentTarget[], recent: RecentTarget[]): RecentTarget[] {
  return [...used, ...recent]
    .filter(
      (target, index, all) =>
        all.findIndex(
          (other) =>
            other.targetAgentId === target.targetAgentId &&
            other.rootId === target.rootId &&
            other.path === target.path,
        ) === index,
    )
    .slice(0, RECENT_LIMIT);
}

export type ReleaseReadFailures = { agents?: Failure; scripts?: Failure; release?: Failure };

/** Clears one read-failure slot, keeping the same map reference when the slot was already empty. */
export function withoutReleaseFailure(
  current: ReleaseReadFailures,
  key: keyof ReleaseReadFailures,
): ReleaseReadFailures {
  if (current[key] === undefined) return current;
  const next = { ...current };
  delete next[key];
  return next;
}
