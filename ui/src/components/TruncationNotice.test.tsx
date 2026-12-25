// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { TruncationNotice } from './TruncationNotice';

/**
 * The notice has two jobs: name how many rows are still missing, and never offer a button that cannot
 * widen anything. The ceiling is the control plane's 1000-row window (L3).
 */

afterEach(cleanup);

describe('a list the control plane cut', () => {
  it('offers to widen the window while there is room', async () => {
    const more = vi.fn();
    render(
      <TruncationNotice truncated total={1500} shown={200} onLoadMore={more} maxShown={1000} />,
    );

    expect(screen.getByText('已显示 200 / 1500 条')).toBeTruthy();
    await userEvent.setup().click(screen.getByRole('button', { name: '加载更多' }));
    expect(more).toHaveBeenCalledOnce();
  });

  it('keeps the count but drops the action once the window is at its ceiling', () => {
    render(
      <TruncationNotice
        truncated
        total={1500}
        shown={1000}
        onLoadMore={() => undefined}
        maxShown={1000}
      />,
    );

    expect(screen.getByText('已显示 1000 / 1500 条')).toBeTruthy();
    expect(screen.queryByRole('button', { name: '加载更多' })).toBeNull();
  });
});
