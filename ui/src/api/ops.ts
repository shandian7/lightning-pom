// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * The two operation summaries: the screen's, with its account counts, and the machine-facing watch, which has
 * none of them by construction. Both are polling surfaces, not push feeds.
 */

import { answered, call, classify, isFailure, jsonOrFail, type Failure } from './core';

/**
 * The page's own counts. `complete=false` marks the three transfer numbers as floors, and `judged` separates
 * an empty `flags` that means "asked and clear" from one that means "nobody asked" - so neither flag is
 * rendered as a status light on its own.
 */
export interface OpsSummary {
  staleMinutes: number;
  members: number;
  activeOwners: number;
  cannotSignIn: number;
  owingPasswordChange: number;
  agents: number;
  revokedAgents: number;
  staleAgents: number;
  /** Machines that have never heartbeated since they were enrolled. */
  neverSeenAgents: number;
  /** Machines that have heartbeated before and have now been silent past the window; revoked excluded. */
  heartbeatStaleAgents: number;
  inFlightTransfers: number;
  cancelRequestedTransfers: number;
  stalledInFlightTransfers: number;
  expiredAbortInstructions: number;
  /** Audit rows this instance lost after the command had already run; the chain check cannot see them. */
  auditGaps: number;
  complete: boolean;
  judged: boolean;
  flags: string[];
}

/**
 * The machine-facing reading: the same fleet and transfer counts without the four account numbers. It is a
 * polling surface, not a push feed - the answer is as fresh as the request that carried it.
 */
export interface OpsWatch {
  staleMinutes: number;
  agents: number;
  revokedAgents: number;
  staleAgents: number;
  inFlightTransfers: number;
  cancelRequestedTransfers: number;
  stalledInFlightTransfers: number;
  expiredAbortInstructions: number;
  /** Audit rows this instance lost after the command had already run; the chain check cannot see them. */
  auditGaps: number;
  complete: boolean;
  judged: boolean;
  flags: string[];
}

function opsQuery(staleMinutes: number, stalledMax?: number, cancelRequestedMax?: number): string {
  const parts = [`staleMinutes=${staleMinutes}`];
  if (stalledMax !== undefined) {
    parts.push(`stalledMax=${stalledMax}`);
  }
  if (cancelRequestedMax !== undefined) {
    parts.push(`cancelRequestedMax=${cancelRequestedMax}`);
  }
  return parts.join('&');
}

/** The two ceilings are optional and their absence is meaningful, so they are only sent when actually given. */
export async function readOpsSummary(
  staleMinutes: number,
  stalledMax?: number,
  cancelRequestedMax?: number,
): Promise<OpsSummary | Failure> {
  const response = await call(
    `/api/v1/ops/summary?${opsQuery(staleMinutes, stalledMax, cancelRequestedMax)}`,
  );
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return body as OpsSummary;
}

/** The machine-facing sibling of the summary; it has no account counts by construction. */
export async function readOpsWatch(
  staleMinutes: number,
  stalledMax?: number,
  cancelRequestedMax?: number,
): Promise<OpsWatch | Failure> {
  const response = await call(
    `/api/v1/ops/watch?${opsQuery(staleMinutes, stalledMax, cancelRequestedMax)}`,
  );
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return body as OpsWatch;
}
