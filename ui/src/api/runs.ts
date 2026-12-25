// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * The asynchronous run shape shared by the command and script routes. A start answers 202 with
 * the run id; the run row is polled with `after` so a dropped connection resumes instead of replaying. The
 * row carries the command channel's digest summary, never argv or output text.
 */

export type CommandRunStatus =
  'QUEUED' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'ABORTED' | 'TIMED_OUT';

export interface CommandRunEvent {
  sequence: number;
  status: CommandRunStatus;
  atEpochMillis: number;
  exitCode: number | null;
  failureReason: string | null;
  stdoutSha256: string | null;
  stdoutBytes: number;
  stderrSha256: string | null;
  stderrBytes: number;
  truncated: boolean;
  outputIncomplete: boolean;
}

export interface CommandRun {
  runId: string;
  agentId: string;
  commandId: string;
  scriptId: string | null;
  status: CommandRunStatus;
  failureReason: string | null;
  exitCode: number | null;
  stdoutSha256: string | null;
  stdoutBytes: number;
  stderrSha256: string | null;
  stderrBytes: number;
  truncated: boolean;
  outputIncomplete: boolean;
  environmentDropped: boolean;
  policyId: string | null;
  cwdRootId: string | null;
  cwdRelative: string | null;
  envNames: string[];
  envSha256: string | null;
  refusalCode: string | null;
  refusalField: string | null;
  createdAtEpochMillis: number;
  startedAtEpochMillis: number | null;
  finishedAtEpochMillis: number | null;
  events: CommandRunEvent[];
}

export interface CommandRunAccepted {
  runId: string;
}

export function isTerminal(status: CommandRunStatus): boolean {
  return (
    status === 'SUCCEEDED' || status === 'FAILED' || status === 'ABORTED' || status === 'TIMED_OUT'
  );
}
