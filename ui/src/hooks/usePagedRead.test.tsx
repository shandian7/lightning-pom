// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, renderHook, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import type { Failure, Page } from '../api/api';
import { usePagedRead } from './usePagedRead';

function pageOf<T>(records: T[]): Page<T> {
  return { records, total: records.length, size: records.length, current: 1, pages: 1 };
}

describe('a paged read', () => {
  it('settles on the page it was given and reports the load', async () => {
    const fetch = vi.fn(async () => pageOf([{ name: 'a' }]));
    const onFailure = vi.fn();
    const onLoaded = vi.fn();
    const { result } = renderHook(() => usePagedRead({ fetch, onFailure, onLoaded }));

    expect(result.current.loading).toBe(true);
    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.page?.records).toEqual([{ name: 'a' }]);
    expect(onLoaded).toHaveBeenCalledOnce();
    expect(onFailure).toHaveBeenCalledWith(null);
  });

  it('hands a failure to the failure slot and leaves the page empty', async () => {
    const failure: Failure = { kind: 'unreachable', code: null, message: { text: 'down' } };
    const fetch = vi.fn(async () => failure);
    const onFailure = vi.fn();
    const { result } = renderHook(() => usePagedRead({ fetch, onFailure }));

    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(onFailure).toHaveBeenCalledWith(failure);
    expect(result.current.page).toBeNull();
  });

  it('re-reads when the page changes', async () => {
    const fetch = vi.fn(async (current: number) => pageOf([{ name: `page-${current}` }]));
    const onFailure = vi.fn();
    const { result } = renderHook(() => usePagedRead({ fetch, onFailure }));

    await waitFor(() => expect(result.current.loading).toBe(false));
    await act(async () => {
      result.current.setPageNo(2);
    });
    await waitFor(() => expect(fetch).toHaveBeenCalledTimes(2));
    expect(fetch).toHaveBeenLastCalledWith(2, 10);
    expect(result.current.page?.records).toEqual([{ name: 'page-2' }]);
  });

  it('drops an answer that arrives after a newer read started', async () => {
    let resolveFirst: (value: Page<{ name: string }>) => void = () => {};
    const fetch = vi.fn((current: number) => {
      if (current === 1) {
        return new Promise<Page<{ name: string }>>((resolve) => {
          resolveFirst = resolve;
        });
      }
      return Promise.resolve(pageOf([{ name: 'page-2' }]));
    });
    const onFailure = vi.fn();
    const { result } = renderHook(() => usePagedRead({ fetch, onFailure }));

    await act(async () => {
      result.current.setPageNo(2);
    });
    await waitFor(() => expect(result.current.page?.records).toEqual([{ name: 'page-2' }]));
    await act(async () => {
      resolveFirst(pageOf([{ name: 'page-1' }]));
    });
    expect(result.current.page?.records).toEqual([{ name: 'page-2' }]);
  });

  it('does not read a tab that is not open until it is enabled', async () => {
    const fetch = vi.fn(async () => pageOf([{ name: 'a' }]));
    const onFailure = vi.fn();
    const { result, rerender } = renderHook(
      ({ enabled }: { enabled: boolean }) => usePagedRead({ fetch, onFailure, enabled }),
      { initialProps: { enabled: false } },
    );

    expect(result.current.loading).toBe(false);
    expect(fetch).not.toHaveBeenCalled();

    rerender({ enabled: true });
    await waitFor(() => expect(result.current.page?.records).toEqual([{ name: 'a' }]));
    expect(fetch).toHaveBeenCalledOnce();
  });

  it('does not write state after its owner unmounts', async () => {
    let resolveFetch: (value: Page<{ name: string }>) => void = () => {};
    const fetch = vi.fn(
      () =>
        new Promise<Page<{ name: string }>>((resolve) => {
          resolveFetch = resolve;
        }),
    );
    const onFailure = vi.fn();
    const { result, unmount } = renderHook(() => usePagedRead({ fetch, onFailure }));
    unmount();
    await act(async () => {
      resolveFetch(pageOf([{ name: 'late' }]));
    });
    expect(result.current.page).toBeNull();
    // The guard's observable promise: a late answer must not reach the failure slot either, so removing the
    // aliveRef check turns this red rather than only warning in the console.
    expect(onFailure).not.toHaveBeenCalled();
  });

  it('reports an unreachable read when the fetch itself rejects', async () => {
    // A transport rejection is an unanswered read, not a spinner that never stops.
    const fetch = vi.fn(async () => {
      throw new Error('socket closed');
    });
    const onFailure = vi.fn();
    const { result } = renderHook(() => usePagedRead({ fetch, onFailure }));

    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.page).toBeNull();
    expect(onFailure).toHaveBeenCalledWith(expect.objectContaining({ kind: 'unreachable' }));
  });
});
