// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { OpsSummary } from '../../api/api';

export const WINDOWS = [7, 30] as const;
const PAGES = ['overview', 'charts'] as const;

export type HomePage = (typeof PAGES)[number];

export function windowOf(value: string | undefined): number {
  const parsed = Number(value);
  return WINDOWS.includes(parsed as (typeof WINDOWS)[number]) ? parsed : 30;
}

export function pageOf(value: string | undefined): HomePage {
  return (PAGES as readonly string[]).includes(value ?? '') ? (value as HomePage) : 'overview';
}

/** Agents that are neither revoked, never seen nor stale. */
export function activeAgentsOf(summary: OpsSummary | null): number | null {
  if (summary === null) {
    return null;
  }
  return Math.max(
    0,
    summary.agents - summary.revokedAgents - summary.neverSeenAgents - summary.heartbeatStaleAgents,
  );
}
