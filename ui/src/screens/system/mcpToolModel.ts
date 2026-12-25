// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { McpReviewStatus, McpRiskClass, McpToolView } from '../../api/api';
import type { MessageKey } from '../../i18n/i18n';

export const REVIEW_STATUSES: McpReviewStatus[] = ['PENDING', 'APPROVED', 'BLOCKED'];

export const REVIEW_KEYS: Record<McpReviewStatus, MessageKey> = {
  PENDING: 'mcp.tools.review.PENDING',
  APPROVED: 'mcp.tools.review.APPROVED',
  BLOCKED: 'mcp.tools.review.BLOCKED',
};

export const RISK_KEYS: Record<McpRiskClass, MessageKey> = {
  READ_ONLY: 'mcp.tools.risk.READ_ONLY',
  WRITE: 'mcp.tools.risk.WRITE',
};

export function statusColor(status: McpReviewStatus): string {
  if (status === 'APPROVED') return 'green';
  if (status === 'BLOCKED') return 'red';
  return 'gold';
}

export function definitionChanged(tool: McpToolView): boolean {
  if (!tool.present) return false;
  // Current sync clears the old approval digest when a definition changes. When a digest is retained and
  // differs, show the stronger explicit "previous approval invalid" warning as well.
  return (
    tool.approvedDefinitionSha256 !== null &&
    tool.approvedDefinitionSha256 !== tool.definitionSha256
  );
}

export function pretty(value: unknown): string {
  if (value === null || value === undefined) return '—';
  if (typeof value === 'string') {
    const trimmed = value.trim();
    if (trimmed.startsWith('{') || trimmed.startsWith('[')) {
      try {
        return JSON.stringify(JSON.parse(trimmed), null, 2);
      } catch {
        return value;
      }
    }
    return value;
  }
  try {
    return JSON.stringify(value, null, 2);
  } catch {
    return String(value);
  }
}

export function rawDefinition(tool: McpToolView): unknown {
  return tool.definition ?? tool.definitionJson ?? tool.inputSchema;
}
