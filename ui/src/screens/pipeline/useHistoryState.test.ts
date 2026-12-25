// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, renderHook } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { useHistoryState } from './useHistoryState';

describe('pipeline draft history', () => {
  it('undoes and redoes immutable updates', () => {
    const { result } = renderHook(() => useHistoryState({ count: 0 }));
    act(() => result.current.update((current) => ({ count: current.count + 1 })));
    act(() => result.current.update((current) => ({ count: current.count + 1 })));
    expect(result.current.value.count).toBe(2);
    expect(result.current.canUndo).toBe(true);
    act(() => result.current.undo());
    expect(result.current.value.count).toBe(1);
    act(() => result.current.redo());
    expect(result.current.value.count).toBe(2);
  });

  it('drops the redo branch after a new edit', () => {
    const { result } = renderHook(() => useHistoryState(['a']));
    act(() => result.current.update(['a', 'b']));
    act(() => result.current.undo());
    act(() => result.current.update(['a', 'c']));
    expect(result.current.canRedo).toBe(false);
    expect(result.current.value).toEqual(['a', 'c']);
  });
});
