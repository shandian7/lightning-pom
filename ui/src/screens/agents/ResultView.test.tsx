// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import type { CommandRun } from '../../api/runs';
import { ResultView } from './ResultView';

function run(overrides: Partial<CommandRun> = {}): CommandRun {
  return {
    runId: 'r-1',
    agentId: 'a-1',
    commandId: 'cmd-1',
    scriptId: null,
    status: 'SUCCEEDED',
    failureReason: null,
    exitCode: 0,
    stdoutSha256: 'abcdef0123456789',
    stdoutBytes: 12,
    stderrSha256: null,
    stderrBytes: 0,
    truncated: false,
    outputIncomplete: false,
    environmentDropped: false,
    policyId: null,
    cwdRootId: null,
    cwdRelative: null,
    envNames: [],
    envSha256: null,
    refusalCode: null,
    refusalField: null,
    createdAtEpochMillis: 1,
    startedAtEpochMillis: 1,
    finishedAtEpochMillis: 2,
    events: [],
    ...overrides,
  };
}

afterEach(() => {
  cleanup();
});

describe('the command result view', () => {
  it('marks a complete run and prints its digest prefix', () => {
    render(<ResultView result={run()} />);
    expect(screen.getByText('cmd-1')).toBeTruthy();
    expect(screen.getByText('完整')).toBeTruthy();
    expect(screen.getByText(/abcdef0123456789/)).toBeTruthy();
  });

  it('marks a failed run with its reason and an absent exit code', () => {
    render(
      <ResultView
        result={run({
          status: 'FAILED',
          failureReason: '拒绝',
          exitCode: null,
          stdoutSha256: null,
        })}
      />,
    );
    expect(screen.getByText(/拒绝/)).toBeTruthy();
    expect(screen.getByText(/无（被中止/)).toBeTruthy();
  });

  it('marks a timed-out truncated run instead of calling it complete', () => {
    render(<ResultView result={run({ status: 'TIMED_OUT', truncated: true })} />);
    expect(screen.getByText('超时')).toBeTruthy();
    expect(screen.getByText('输出被截断')).toBeTruthy();
    expect(screen.queryByText('完整')).toBeNull();
  });

  it('names the refusal code so a denied command reads as one, not as a crash', () => {
    render(
      <ResultView
        result={run({
          status: 'FAILED',
          failureReason: 'POLICY_REFUSED:EXEC_PATH_OUTSIDE_ROOTS',
          refusalCode: 'EXEC_PATH_OUTSIDE_ROOTS',
          refusalField: 'workingDirectory',
        })}
      />,
    );
    expect(screen.getByText('被拒绝：EXEC_PATH_OUTSIDE_ROOTS')).toBeTruthy();
  });
});
