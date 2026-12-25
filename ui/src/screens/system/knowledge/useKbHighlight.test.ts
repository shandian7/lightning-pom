// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, renderHook } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { useKbHighlight } from './useKbHighlight';

afterEach(() => {
  vi.useRealTimers();
});

describe('useKbHighlight', () => {
  it('replaces an earlier timer and clears the highlight after four seconds', () => {
    vi.useFakeTimers();
    const { result } = renderHook(() => useKbHighlight());

    act(() => result.current.flashRow('doc-1'));
    expect(result.current.highlighted).toBe('doc-1');
    act(() => {
      vi.advanceTimersByTime(3000);
    });
    act(() => result.current.flashRow('doc-2'));
    expect(result.current.highlighted).toBe('doc-2');
    act(() => {
      vi.advanceTimersByTime(3999);
    });
    expect(result.current.highlighted).toBe('doc-2');
    act(() => {
      vi.advanceTimersByTime(1);
    });
    expect(result.current.highlighted).toBeNull();
  });

  it('clears a pending timer when the hook unmounts', () => {
    vi.useFakeTimers();
    const { result, unmount } = renderHook(() => useKbHighlight());

    act(() => result.current.flashRow('doc-1'));
    expect(vi.getTimerCount()).toBe(1);
    unmount();
    expect(vi.getTimerCount()).toBe(0);
  });
});
