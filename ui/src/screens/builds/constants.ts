// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { BuildRunStatus, ReleaseStatus, ReleaseStepStatus } from '../../api/api';

/** The six run states, coloured by what they mean to the person reading the history. */
export const RUN_STATUS_COLOR: Record<BuildRunStatus, string> = {
  QUEUED: 'default',
  RUNNING: 'processing',
  SUCCEEDED: 'success',
  FAILED: 'error',
  CANCELLED: 'warning',
  UP_TO_DATE: 'default',
};

export const RELEASE_STATUS_COLOR: Record<ReleaseStatus, string> = {
  RUNNING: 'processing',
  SUCCEEDED: 'success',
  PARTIAL: 'warning',
  FAILED: 'error',
  CANCELLED: 'default',
};

/** A skipped script is deliberately not an error: nothing was configured to run. */
export const STEP_STATUS_COLOR: Record<ReleaseStepStatus, string> = {
  SUCCEEDED: 'success',
  FAILED: 'error',
  SKIPPED: 'default',
};

/** A running run is polled; a terminal one is evidence and is not asked again. */
export function isRunInFlight(status: BuildRunStatus): boolean {
  return status === 'QUEUED' || status === 'RUNNING';
}

/** The transcript pane: monospace, wrapped, and tall enough for a build's tail without owning the page. */
export const LOG_STYLE = {
  margin: 0,
  padding: 12,
  borderRadius: 6,
  background: 'var(--lp-panel-2)',
  fontFamily: 'ui-monospace, SFMono-Regular, Menlo, monospace',
  fontSize: 12,
  lineHeight: 1.5,
  whiteSpace: 'pre-wrap',
  wordBreak: 'break-word',
  maxHeight: 420,
  overflow: 'auto',
} as const;

/** Artifact paths are one per line, the same way the control plane stores and validates them. */
export function parseArtifactPaths(text: string): string[] {
  return text
    .split('\n')
    .map((line) => line.trim())
    .filter((line) => line.length > 0);
}
