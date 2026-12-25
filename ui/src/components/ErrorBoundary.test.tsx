// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ErrorBoundary } from './ErrorBoundary';

function Explodes(): never {
  throw new Error('a screen failed');
}

let broken = true;
function Maybe(): ReactNode {
  if (broken) {
    throw new Error('a screen failed');
  }
  return <p>recovered</p>;
}

describe('the console boundary', () => {
  afterEach(() => {
    cleanup();
    vi.restoreAllMocks();
  });

  it('keeps a sentence on screen when a screen throws', () => {
    // React logs the caught error; the assertion is about the fallback the operator sees.
    vi.spyOn(console, 'error').mockImplementation(() => undefined);

    render(
      <ErrorBoundary>
        <Explodes />
      </ErrorBoundary>,
    );

    expect(screen.getByText('这一屏没能画出来')).toBeTruthy();
    expect(screen.getByRole('button', { name: /重新载入/ })).toBeTruthy();
  });

  it('retry remounts the screen without a page reload', () => {
    vi.spyOn(console, 'error').mockImplementation(() => undefined);
    broken = true;

    render(
      <ErrorBoundary>
        <Maybe />
      </ErrorBoundary>,
    );
    expect(screen.getByText('这一屏没能画出来')).toBeTruthy();

    broken = false;
    fireEvent.click(screen.getByRole('button', { name: /重试这一屏/ }));

    expect(screen.getByText('recovered')).toBeTruthy();
  });

  it('switching the key remounts a failed screen clean', () => {
    vi.spyOn(console, 'error').mockImplementation(() => undefined);

    const { rerender } = render(
      <ErrorBoundary key="a">
        <Explodes />
      </ErrorBoundary>,
    );
    expect(screen.getByText('这一屏没能画出来')).toBeTruthy();

    rerender(
      <ErrorBoundary key="b">
        <p>fine</p>
      </ErrorBoundary>,
    );

    expect(screen.getByText('fine')).toBeTruthy();
  });
});
