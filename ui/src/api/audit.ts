// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * The tenant's audit chain: the newest-first tail, the forward page from a real seq, and the health walk that
 * says whether the chain verified completely or stopped at its cap.
 */

import { answered, call, classify, isFailure, jsonOrFail, type Failure } from './core';

/**
 * One recorded fact in the tenant's chain. `target` and `detail` are normalized to `""` upstream rather than
 * nullable, and the two hashes travel in the response on purpose: verification is supposed to be possible for
 * someone who does not control the database.
 */
export interface AuditEntry {
  /** A per-tenant counter starting at 1, so it fits a JS number. The 64-bit caveat is only about the
   * `beforeSeq` sentinel below - `Long.MAX_VALUE` does not, and sending a rounded copy of it silently reads
   * the wrong end of the chain. */
  seq: number;
  id: string;
  occurredAtEpochMillis: number;
  actor: string;
  action: string;
  target: string;
  detail: string;
  hash: string;
  prevHash: string;
  /** The source address read out of detail at read time (`source=`/`clientIp=`), or null when none was recorded. */
  sourceIp: string | null;
  /** LOCAL (loopback), PRIVATE (RFC1918/CGNAT/link-local/ULA), PUBLIC, NONE (no or unparseable address). */
  ipScope: 'LOCAL' | 'PRIVATE' | 'PUBLIC' | 'NONE' | string;
  /** The place label from the loaded geo dataset; null for non-public scopes or unmatched public addresses. */
  ipLocation: string | null;
}

export interface AuditTailPage {
  entries: AuditEntry[];
  /** A verdict on this page and nothing else - the anchors below it were not read. */
  intact: boolean;
  brokenAtSeq: number | null;
  hasOlder: boolean;
}

/** The forward page: entries after the cursor, oldest first, and whether another page exists above it. */
export interface AuditPage {
  entries: AuditEntry[];
  intact: boolean;
  brokenAtSeq: number | null;
  possiblyMore: boolean;
}

export interface AuditHealth {
  events: number;
  intact: boolean;
  brokenAtSeq: number | null;
  /** false means the walk stopped at its cap, which is not the same answer as "verified and intact". */
  complete: boolean;
  /**
   * What the newest anchor comparison found: INTACT, CONTRADICTED, UNANCHORED, DISABLED or UNCOMPARED.
   * Five different facts, none of which is another's "intact" - the chain walk alone cannot see a rewrite
   * whose links were recomputed, and the anchor is the witness that can.
   */
  anchorVerdict: string;
  anchorAnchoredSeq: number;
  anchorHeadSeq: number;
  anchorObservedAtEpochMillis: number | null;
  /** How old that comparison is, in milliseconds; null when there has been none. */
  anchorAgeMillis: number | null;
  /** Whether the comparison has aged past what this deployment treats as current. */
  anchorStale: boolean;
  anchorProblem: string | null;
}

export async function readAuditTail(
  beforeSeq: number | null,
  limit = 50,
): Promise<AuditTailPage | Failure> {
  // Left out rather than sent as a big number: the server's default is Long.MAX_VALUE and JS cannot hold it.
  const query = beforeSeq === null ? `limit=${limit}` : `beforeSeq=${beforeSeq}&limit=${limit}`;
  const response = await call(`/api/v1/audit/tail?${query}`);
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
  return body as AuditTailPage;
}

export async function readAuditHealth(): Promise<AuditHealth | Failure> {
  const response = await call('/api/v1/audit/health');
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
  return body as AuditHealth;
}

/**
 * Reads forward from a real seq. Unlike the tail reader there is no Long.MAX_VALUE sentinel here: the caller
 * always holds a seq it has seen, and the first page starts at 0.
 */
export async function readAuditPage(afterSeq: number, limit = 50): Promise<AuditPage | Failure> {
  const response = await call(`/api/v1/audit?afterSeq=${afterSeq}&limit=${limit}`);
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
  return body as AuditPage;
}
