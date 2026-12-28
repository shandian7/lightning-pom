// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useRef, useState } from 'react';
import {
  isFailure,
  readAuditHealth,
  readAuditPage,
  readAuditTail,
  type AuditHealth,
  type Failure,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import {
  EMPTY_WINDOW,
  mergeTail,
  snapshotOf,
  windowOfSnapshot,
  type ChainWindow,
} from './auditChainWindow';
import { PAGE, type ChainMode, type WindowSnapshot } from './chainReading';
import { useAuditChainPaging } from './useAuditChainPaging';

/**
 * The audit chain window's state and reads. A jump moves the cursor, not the window's size; the window
 * before a jump is kept once so "back" restores exactly what the operator left.
 */
export function useAuditChain() {
  const onReadFailure = useReport('chain');
  const onOperationFailure = useReport('chain-op');
  const [mode, setMode] = useState<ChainMode>('tail');
  const [window, setWindow] = useState<ChainWindow>(EMPTY_WINDOW);
  const [health, setHealth] = useState<AuditHealth | null>(null);
  const [readFailures, setReadFailures] = useState<{
    window?: Failure;
    health?: Failure;
  }>({});
  const readFailuresRef = useRef<{ window?: Failure; health?: Failure }>({});
  const noteRead = useCallback(
    (key: 'window' | 'health', failure: Failure | null) => {
      const next = { ...readFailuresRef.current };
      if (failure === null) {
        delete next[key];
      } else {
        next[key] = failure;
      }
      readFailuresRef.current = next;
      setReadFailures(next);
      onReadFailure(escalatedFailure(Object.values(next)));
    },
    [onReadFailure],
  );
  const [loading, setLoading] = useState(true);
  // A jump moves the cursor, not the window's size: the tail keeps reading backwards from the page that
  // ends at the jumped seq, and the head keeps walking forward from the segment that holds it.
  const [tailAnchor, setTailAnchor] = useState<number | null>(null);
  const [headStart, setHeadStart] = useState(0);
  const [jumpSeq, setJumpSeq] = useState<number | null>(null);
  // One level of undo is enough: a jump is a deliberate move, and "back" means the window the operator
  // left, not a session-long history.
  const [beforeJump, setBeforeJump] = useState<WindowSnapshot | null>(null);
  // The cursor for a page has to come from the window in hand at the moment of the click, not from the
  // closure of whichever render scheduled it: a refresh can land in between.
  const entriesRef = useRef(window.entries);
  entriesRef.current = window.entries;
  const pageInFlight = useRef(false);

  const reload = useCallback(async () => {
    setLoading(true);
    if (mode === 'head') {
      const [page, check] = await Promise.all([readAuditPage(headStart, PAGE), readAuditHealth()]);
      if (isFailure(page)) {
        noteRead('window', page);
        setWindow((current) => ({ ...current, unread: true }));
        setLoading(false);
        return false;
      }
      setWindow((current) => ({
        ...current,
        entries: page.entries,
        intact: page.intact,
        brokenAtSeq: page.brokenAtSeq,
        possiblyMore: page.possiblyMore,
        unread: false,
      }));
      noteRead('window', null);
      if (isFailure(check)) {
        noteRead('health', check);
      } else {
        noteRead('health', null);
        setHealth(check);
      }
      setLoading(false);
      return true;
    }
    const [tail, check] = await Promise.all([readAuditTail(tailAnchor, PAGE), readAuditHealth()]);
    if (isFailure(tail)) {
      noteRead('window', tail);
      setWindow((current) => ({ ...current, unread: true }));
      setLoading(false);
      return false;
    }
    // A refresh re-reads the window's own page; mergeTail keeps older pages already fetched and composes
    // two answers by landing order instead of letting the last overwrite the other.
    setWindow((current) => ({
      ...current,
      entries: mergeTail(current.entries, tail.entries),
      intact: tail.intact,
      brokenAtSeq: tail.brokenAtSeq,
      hasOlder: tail.hasOlder,
      unread: false,
    }));
    noteRead('window', null);
    if (isFailure(check)) {
      noteRead('health', check);
    } else {
      noteRead('health', null);
      setHealth(check);
    }
    setLoading(false);
    return true;
  }, [headStart, mode, noteRead, tailAnchor]);

  const { refresh, lastReadAt, stale } = useLiveRefresh(reload, { subject: mode });

  const { loadOlder, loadNext } = useAuditChainPaging({
    entriesRef,
    pageInFlight,
    noteRead,
    onOperationFailure,
    setWindow,
    setLoading,
  });

  /**
   * Replaces the window instead of extending it, because a jump is "show me that part of the chain", not
   * "continue from here". The cursor stays a cursor: the tail reads the page ending at the seq, the head the
   * page whose aligned start holds it, so both keep their hashes-anchored verdict for exactly the rows shown.
   */
  const jump = useCallback(async () => {
    if (jumpSeq === null || jumpSeq < 1 || pageInFlight.current) {
      return;
    }
    // Captured before the request: a read landing while the jump is in flight must not change what "back"
    // returns to, and a refused jump must leave the previous window as it was.
    const previous = snapshotOf(window, mode, tailAnchor, headStart);
    pageInFlight.current = true;
    setLoading(true);
    try {
      if (mode === 'tail') {
        const answer = await readAuditTail(jumpSeq + 1, PAGE);
        if (isFailure(answer)) {
          noteRead('window', answer);
        } else {
          setWindow((current) => ({
            ...current,
            entries: answer.entries,
            intact: answer.intact,
            brokenAtSeq: answer.brokenAtSeq,
            hasOlder: answer.hasOlder,
          }));
          setTailAnchor(jumpSeq + 1);
          setBeforeJump(previous);
          noteRead('window', null);
        }
        return;
      }
      const start = Math.floor((jumpSeq - 1) / PAGE) * PAGE;
      const answer = await readAuditPage(start, PAGE);
      if (isFailure(answer)) {
        noteRead('window', answer);
      } else {
        setWindow((current) => ({
          ...current,
          entries: answer.entries,
          intact: answer.intact,
          brokenAtSeq: answer.brokenAtSeq,
          possiblyMore: answer.possiblyMore,
        }));
        setHeadStart(start);
        setBeforeJump(previous);
        noteRead('window', null);
      }
    } finally {
      pageInFlight.current = false;
      setLoading(false);
    }
  }, [headStart, jumpSeq, mode, noteRead, tailAnchor, window]);

  const restore = useCallback(() => {
    if (beforeJump === null) {
      return;
    }
    setWindow(windowOfSnapshot(beforeJump));
    setTailAnchor(beforeJump.tailAnchor);
    setHeadStart(beforeJump.headStart);
    setBeforeJump(null);
  }, [beforeJump]);

  const switchMode = useCallback((next: ChainMode) => {
    setWindow((current) => ({ ...current, entries: null, unread: false }));
    setTailAnchor(null);
    setHeadStart(0);
    setMode(next);
  }, []);

  return {
    mode,
    ...window,
    health,
    readFailures,
    loading,
    tailAnchor,
    headStart,
    jumpSeq,
    setJumpSeq,
    beforeJump,
    refresh,
    lastReadAt,
    stale,
    loadOlder,
    loadNext,
    jump,
    restore,
    switchMode,
  };
}

export type AuditChainModel = ReturnType<typeof useAuditChain>;
