// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { Agent } from '../../api/api';

export type AgentStatusFilter = 'stale' | 'never-seen';

const AGENT_STALE_AFTER_MILLIS = 15 * 60_000;

export function agentStatusOf(value: string | undefined): AgentStatusFilter | null {
  return value === 'stale' || value === 'never-seen' ? value : null;
}

export function matchesAgentStatus(agent: Agent, status: AgentStatusFilter, now: number): boolean {
  const lastSeen = agent.lastSeenAtEpochMillis;
  if (agent.revokedAtEpochMillis !== null) {
    return false;
  }
  if (status === 'never-seen') {
    return lastSeen === null || lastSeen === agent.enrolledAtEpochMillis;
  }
  return (
    lastSeen !== null &&
    lastSeen !== agent.enrolledAtEpochMillis &&
    now - lastSeen > AGENT_STALE_AFTER_MILLIS
  );
}
