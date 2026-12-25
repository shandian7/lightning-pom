// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { AuditEntry, AuditHealth } from '../../api/api';
import { t } from '../../i18n/i18n';

export const PAGE = 50;

export type ChainMode = 'tail' | 'head';

/** The window as it stood before a jump, so "back" restores what was on screen rather than re-deriving it. */
export type WindowSnapshot = {
  mode: ChainMode;
  entries: AuditEntry[];
  intact: boolean;
  brokenAtSeq: number | null;
  hasOlder: boolean;
  possiblyMore: boolean;
  unread: boolean;
  tailAnchor: number | null;
  headStart: number;
};

/**
 * Where the window in hand sits in the whole chain, in pages.
 *
 * <p>The count is derived, not stored: a page has no number of its own, only a seq range, so the segment is
 * `seq` measured from an end of the chain. From the head that end is fixed at 1. From the tail it is the top,
 * which the health walk only knows when it reached the end - a capped walk is a lower bound, not a total, and
 * this returns no tail segments rather than inventing one.
 */
export function segmentReading(
  entries: AuditEntry[] | null,
  mode: ChainMode,
  health: AuditHealth | null,
  liveTail: boolean,
): { first: number; last: number; total: number | null } | null {
  if (entries === null || entries.length === 0) {
    return null;
  }
  let oldest = Number.MAX_SAFE_INTEGER;
  let newest = 0;
  for (const row of entries) {
    oldest = Math.min(oldest, row.seq);
    newest = Math.max(newest, row.seq);
  }
  const walked = health?.complete ? Math.max(health.events, newest) : null;
  const total = walked === null ? null : Math.ceil(walked / PAGE);
  if (mode === 'head') {
    const first = Math.max(1, Math.floor((oldest - 1) / PAGE) + 1);
    const last = Math.max(first, Math.floor((newest - 1) / PAGE) + 1);
    return { first, last, total };
  }
  // Without a completed walk the top of the chain is only known while the window is still anchored to it;
  // after a jump into the middle it would be a guess, and a wrong page number is worse than none.
  const top = walked ?? (liveTail ? newest : null);
  if (top === null) {
    return null;
  }
  const first = Math.max(1, Math.floor((top - newest) / PAGE) + 1);
  const last = Math.max(first, Math.floor((top - oldest) / PAGE) + 1);
  return { first, last, total };
}

/**
 * What the outside witness says, in the words of the verdict itself.
 *
 * <p>The chain walk answers whether every link still verifies against its predecessor, which a rewrite that
 * recomputed every hash after the edit passes. The anchor is the witness taken outside the database, and its
 * verdict is the one that can see that. The age is part of the answer rather than a detail of it: a
 * comparison made last week says what was true last week, and a stale one is never reported as current.
 */
export function anchorVerdictReading(health: AuditHealth | null): string {
  if (health === null) {
    return '';
  }
  const verdict =
    health.anchorVerdict === 'INTACT'
      ? 'chain.anchorIntact'
      : health.anchorVerdict === 'CONTRADICTED'
        ? 'chain.anchorContradicted'
        : health.anchorVerdict === 'UNANCHORED'
          ? 'chain.anchorUnanchored'
          : health.anchorVerdict === 'DISABLED'
            ? 'chain.anchorDisabled'
            : 'chain.anchorUncompared';
  const age =
    health.anchorAgeMillis === null ? '' : t('chain.anchorAge', { age: health.anchorAgeMillis });
  const stale = health.anchorStale ? t('chain.anchorStale') : '';
  const problem =
    health.anchorProblem === null
      ? ''
      : t('chain.anchorProblem', { problem: health.anchorProblem });
  return t('chain.anchor', { verdict: t(verdict), age: age + stale }) + problem;
}

export function segmentLabel(reading: {
  first: number;
  last: number;
  total: number | null;
}): string {
  const range =
    reading.first === reading.last ? `${reading.first}` : `${reading.first}–${reading.last}`;
  return reading.total === null
    ? t('chain.segmentNoTotal', { range })
    : t('chain.segment', { range, total: reading.total });
}
