// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Failure } from '../api/api';
import { FailureAlerts } from './FailureAlerts';
import { FailureReporterProvider } from './FailureReporter';

afterEach(cleanup);

const UNREACHABLE: Failure = {
  kind: 'unreachable',
  code: null,
  message: { key: 'failure.unreachable' },
  detail: { text: 'connection refused' },
};

const REFUSED: Failure = {
  kind: 'forbidden',
  code: 'PASSWORD_CHANGE_REQUIRED',
  message: { text: 'rotate first' },
};

describe('the console alert region', () => {
  it('shows one alert per named slot instead of letting the last answer win', () => {
    render(
      <FailureReporterProvider report={() => () => {}}>
        <FailureAlerts failures={{ agents: UNREACHABLE, ops: REFUSED }} />
      </FailureReporterProvider>,
    );

    expect(screen.getByText('控制面没有应答，请确认它在运行')).toBeTruthy();
    expect(screen.getByText('rotate first')).toBeTruthy();
    expect(document.querySelectorAll('.ant-alert')).toHaveLength(2);
  });

  it('closes the slot that owns the alert, not the whole region', async () => {
    const report = vi.fn(() => () => {});
    const user = userEvent.setup();
    const { container } = render(
      <FailureReporterProvider report={report}>
        <FailureAlerts failures={{ agents: UNREACHABLE, ops: REFUSED }} />
      </FailureReporterProvider>,
    );

    const close = container.querySelector('button.ant-alert-close-icon');
    if (close === null) {
      expect.fail('the alert region renders no closable alert');
    }
    await user.click(close);

    expect(report).toHaveBeenCalledWith('agents');
  });

  it('folds an unreachable read into the reconnect banner instead of diagnosing a fault', () => {
    render(
      <FailureReporterProvider report={() => () => {}}>
        <FailureAlerts failures={{ agents: UNREACHABLE, ops: REFUSED }} reconnecting />
      </FailureReporterProvider>,
    );

    // The restart's own sentence, once - not one per read that happened to be in flight when it started.
    expect(screen.getByText('平台正在重启或升级，正在重连…')).toBeTruthy();
    expect(screen.queryByText('控制面没有应答，请确认它在运行')).toBeNull();
    // A slot that carries a real answer is not swallowed by the wait.
    expect(screen.getByText('rotate first')).toBeTruthy();
  });
});
