// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import {
  isFailure,
  listConfigBuildReleases,
  type BuildReleaseTargetView,
  type BuildReleaseView,
  type BuildReleaseWrite,
  type Failure,
} from '../../api/api';
import type { ReleasePrefill } from './ReleaseModal';

/** Outcome of the whole-history read: rows when complete, or the failure that stopped it. */
export type HistoryLoad =
  | { rows: BuildReleaseView[]; failure?: undefined }
  | {
      rows: null;
      failure?: Failure;
    };

/**
 * Reads every page of the configuration's release history (capped at 20 pages, three pages in flight)
 * for the rollback picker. A refused page is returned as the failure and never replaced by a truncated
 * list.
 */
export async function loadReleaseHistory(configId: string): Promise<HistoryLoad> {
  const first = await listConfigBuildReleases(configId, 1, 200);
  if (isFailure(first)) return { rows: null, failure: first };
  let all = first.records;
  const pages = Math.min(first.pages, 20);
  const results: Awaited<ReturnType<typeof listConfigBuildReleases>>[] = [];
  results[1] = first;
  let nextPage = 2;
  const workers = Array.from({ length: Math.min(3, Math.max(0, pages - 1)) }, async () => {
    while (nextPage <= pages) {
      const current = nextPage;
      nextPage += 1;
      results[current] = await listConfigBuildReleases(configId, current, 200);
    }
  });
  await Promise.all(workers);
  for (let current = 2; current <= pages; current += 1) {
    const next = results[current];
    if (!next || isFailure(next)) {
      return next ? { rows: null, failure: next } : { rows: null };
    }
    all = all.concat(next.records);
  }
  return { rows: all };
}

/** The prefill that reopens the release form with a batch's targets and scripts. */
export function prefillOf(batch: BuildReleaseView, notice: string): ReleasePrefill {
  return {
    targets: batch.targets.map((target) => ({
      targetAgentId: target.agentId,
      rootId: target.rootId,
      path: target.targetPath,
      replaceExisting: target.replaceExisting,
    })),
    preScriptId: batch.preScriptId,
    postScriptId: batch.postScriptId,
    notice,
  };
}

/** The write that re-runs a batch's scripts against a new set of targets. */
export function copyRequest(
  batch: BuildReleaseView,
  targets: BuildReleaseTargetView[],
): BuildReleaseWrite {
  return {
    targets: targets.map((target) => ({
      targetAgentId: target.agentId,
      rootId: target.rootId,
      path: target.targetPath,
      replaceExisting: target.replaceExisting,
    })),
    ...(batch.preScriptId == null ? {} : { preScriptId: batch.preScriptId }),
    ...(batch.postScriptId == null ? {} : { postScriptId: batch.postScriptId }),
  };
}
