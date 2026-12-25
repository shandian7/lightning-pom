// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { CommandRunStatus, ScriptRunStatus } from '../../api/api';

export const STATUS_COLOR: Record<ScriptRunStatus, string> = {
  COMPLETED: 'success',
  FAILED: 'error',
  ABORTED: 'default',
  TIMED_OUT: 'warning',
};

export const COMMAND_RUN_STATUS_COLOR: Record<CommandRunStatus, string> = {
  QUEUED: 'default',
  RUNNING: 'processing',
  SUCCEEDED: 'success',
  FAILED: 'error',
  ABORTED: 'default',
  TIMED_OUT: 'warning',
};

export const BODY_STYLE = {
  margin: 0,
  padding: 12,
  borderRadius: 6,
  background: 'var(--lp-panel-2)',
  fontFamily: 'ui-monospace, SFMono-Regular, Menlo, monospace',
  fontSize: 12,
  lineHeight: 1.5,
  whiteSpace: 'pre-wrap',
  wordBreak: 'break-word',
  maxHeight: 320,
  overflow: 'auto',
} as const;
