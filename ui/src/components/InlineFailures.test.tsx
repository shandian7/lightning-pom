// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Failure } from '../api/api';
import { InlineFailures } from './InlineFailures';

afterEach(cleanup);

const FAILURE: Failure = {
  kind: 'unknown',
  code: 'BUILD_RUNNER_OFFLINE',
  message: { text: 'the named runner is not connected' },
  detail: { key: 'failure.code.buildRunnerOffline' },
};

describe('an inline failure stack', () => {
  it('folds identical answers into one alert', () => {
    render(<InlineFailures failures={[FAILURE, { ...FAILURE }]} onRetry={() => {}} />);

    expect(document.querySelectorAll('.ant-alert')).toHaveLength(1);
    expect(screen.getByText('构建资源')).toBeTruthy();
  });

  it('hands the retry back to the page that owns the reads', async () => {
    const user = userEvent.setup();
    const retry = vi.fn();
    render(<InlineFailures failures={[FAILURE]} onRetry={retry} />);

    await user.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(retry).toHaveBeenCalledTimes(1);
  });

  it('leaves a session-level refusal to the shell', () => {
    render(
      <InlineFailures
        failures={[
          {
            kind: 'unreachable',
            code: null,
            message: { key: 'failure.unreachable' },
          },
        ]}
        onRetry={() => {}}
      />,
    );

    expect(document.querySelectorAll('.ant-alert')).toHaveLength(0);
  });
});
