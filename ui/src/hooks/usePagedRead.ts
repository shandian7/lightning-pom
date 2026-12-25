// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useRef, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  isFailure,
  unreachableFailure,
  type Failure,
  type Page,
} from '../api/api';

/**
 * The one paged-list read: page state, its pager wiring, the in-flight flag and the failure slot that
 * every server-paged table used to handwrite. `fetch` must be a stable reference (a module function or
 * a useCallback) - it re-runs whenever it, the page or the size changes, which is exactly when the
 * answer could differ. The callbacks ride in refs rather than in the reload identity: a caller whose
 * failure slot is recreated per render (a test's reporter, say) must not turn every render into a
 * re-read. `onLoaded` is the post-read hook for callers that keep derived state in sync with the fresh
 * rows (a selection, say); without one the read just settles.
 *
 * `enabled` is for a read that lives behind a tab: a pane nobody has opened must not fetch, and
 * flipping the flag on runs the first read. Switching it off keeps the last answer rather than
 * clearing it, so returning to the tab shows rows while the new read lands.
 *
 * Two guards keep the answer honest: `aliveRef` drops a read whose owner unmounted while it was in
 * flight, and `seqRef` drops one that a newer read has already superseded - two quick page clicks would
 * otherwise let the slower earlier answer land last and show the wrong page.
 */
export function usePagedRead<T>(props: {
  fetch: (current: number, size: number) => Promise<Page<T> | Failure>;
  onFailure: (failure: Failure | null) => void;
  onLoaded?: (page: Page<T>) => void;
  enabled?: boolean;
}) {
  const { fetch } = props;
  const enabled = props.enabled ?? true;
  const failureRef = useRef(props.onFailure);
  failureRef.current = props.onFailure;
  const loadedRef = useRef(props.onLoaded);
  loadedRef.current = props.onLoaded;
  const [page, setPage] = useState<Page<T> | null>(null);
  const [pageNo, setPageNo] = useState(1);
  const [pageSize, setPageSize] = useState(DEFAULT_PAGE_SIZE);
  const [loading, setLoading] = useState(enabled);
  const aliveRef = useRef(false);
  const seqRef = useRef(0);

  useEffect(() => {
    aliveRef.current = true;
    return () => {
      aliveRef.current = false;
    };
  }, []);

  const reload = useCallback(async (): Promise<boolean> => {
    const seq = ++seqRef.current;
    setLoading(true);
    let answer: Page<T> | Failure;
    try {
      answer = await fetch(pageNo, pageSize);
    } catch (error) {
      // A rejection is an unanswered read, not a spinner that never stops: report it and clear the flag.
      if (aliveRef.current && seq === seqRef.current) {
        setLoading(false);
        failureRef.current(unreachableFailure(error));
      }
      return false;
    }
    if (!aliveRef.current || seq !== seqRef.current) {
      return false;
    }
    setLoading(false);
    if (isFailure(answer)) {
      failureRef.current(answer);
      return false;
    }
    failureRef.current(null);
    setPage(answer);
    loadedRef.current?.(answer);
    return true;
  }, [fetch, pageNo, pageSize]);

  useEffect(() => {
    if (!enabled) {
      setLoading(false);
      return;
    }
    void reload();
  }, [enabled, reload]);

  return { page, pageNo, setPageNo, pageSize, setPageSize, loading, reload };
}
