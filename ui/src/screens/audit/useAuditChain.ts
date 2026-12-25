// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useRef, useState } from 'react';
import {
  isFailure,
  readAuditHealth,
  readAuditPage,
  readAuditTail,
  type AuditEntry,
  type AuditHealth,
  type Failure,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { PAGE, type ChainMode, type WindowSnapshot } from './chainReading';

/**
 * The audit chain window's state and reads. A jump moves the cursor, not the window's size; the window
 * before a jump is kept once so "back" restores exactly what the operator left.
 */
export function useAuditChain() {
  const onReadFailure = useReport('chain');
  const onOperationFailure = useReport('chain-op');
  const [mode, setMode] = useState<ChainMode>('tail');
  const [entries, setEntries] = useState<AuditEntry[] | null>(null);
  const [intact, setIntact] = useState(true);
  const [brokenAtSeq, setBrokenAtSeq] = useState<number | null>(null);
  const [hasOlder, setHasOlder] = useState(false);
  const [possiblyMore, setPossiblyMore] = useState(false);
  const [unread, setUnread] = useState(false);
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
  const entriesRef = useRef(entries);
  entriesRef.current = entries;
  const pageInFlight = useRef(false);

  const reload = useCallback(async () => {
    setLoading(true);
    if (mode === 'head') {
      const [page, check] = await Promise.all([readAuditPage(headStart, PAGE), readAuditHealth()]);
      if (isFailure(page)) {
        noteRead('window', page);
        setUnread(true);
        setLoading(false);
        return false;
      }
      setEntries(page.entries);
      setIntact(page.intact);
      setBrokenAtSeq(page.brokenAtSeq);
      setPossiblyMore(page.possiblyMore);
      setUnread(false);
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
      setUnread(true);
      setLoading(false);
      return false;
    }
    // A refresh re-reads the window's own page; it must not discard the older pages the operator asked for. This
    // and loadOlder both update through the functional form, so whichever answer lands last composes with
    // the other instead of overwriting it.
    setEntries((current) => {
      if (current === null) {
        return tail.entries;
      }
      if (tail.entries.length === 0) {
        return current;
      }
      const oldestFresh = Math.min(...tail.entries.map((row) => row.seq));
      return [...tail.entries, ...current.filter((row) => row.seq < oldestFresh)];
    });
    setIntact(tail.intact);
    setBrokenAtSeq(tail.brokenAtSeq);
    setHasOlder(tail.hasOlder);
    setUnread(false);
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

  const loadOlder = useCallback(async () => {
    // The cursor is the oldest seq of the window in hand; the first request omits beforeSeq and the server
    // starts at its own Long.MAX_VALUE, which is a number this side cannot represent and must never invent.
    const held = entriesRef.current;
    if (held === null || held.length === 0) {
      onOperationFailure({
        kind: 'unknown',
        code: null,
        message: { key: 'chain.noCursor' },
        detail: { key: 'common.noRequestSent' },
      });
      return;
    }
    if (pageInFlight.current) {
      return;
    }
    pageInFlight.current = true;
    const oldest = held.reduce((min, row) => Math.min(min, row.seq), Number.MAX_SAFE_INTEGER);
    setLoading(true);
    try {
      const answer = await readAuditTail(oldest, PAGE);
      if (isFailure(answer)) {
        noteRead('window', answer);
      } else {
        setEntries((current) => {
          if (current === null) {
            return answer.entries;
          }
          const floor = current.reduce(
            (min, row) => Math.min(min, row.seq),
            Number.MAX_SAFE_INTEGER,
          );
          return [...current, ...answer.entries.filter((row) => row.seq < floor)];
        });
        setIntact(answer.intact);
        setBrokenAtSeq(answer.brokenAtSeq);
        setHasOlder(answer.hasOlder);
        noteRead('window', null);
      }
    } finally {
      pageInFlight.current = false;
      setLoading(false);
    }
  }, [noteRead, onOperationFailure]);

  const loadNext = useCallback(async () => {
    const held = entriesRef.current;
    if (held === null || held.length === 0) {
      onOperationFailure({
        kind: 'unknown',
        code: null,
        message: { key: 'chain.noCursor' },
        detail: { key: 'common.noRequestSent' },
      });
      return;
    }
    if (pageInFlight.current) {
      return;
    }
    pageInFlight.current = true;
    const newest = held.reduce((max, row) => Math.max(max, row.seq), 0);
    setLoading(true);
    try {
      const answer = await readAuditPage(newest, PAGE);
      if (isFailure(answer)) {
        noteRead('window', answer);
      } else {
        setEntries((current) => {
          if (current === null) {
            return answer.entries;
          }
          return [...current, ...answer.entries.filter((row) => row.seq > newest)];
        });
        setIntact(answer.intact);
        setBrokenAtSeq(answer.brokenAtSeq);
        setPossiblyMore(answer.possiblyMore);
        noteRead('window', null);
      }
    } finally {
      pageInFlight.current = false;
      setLoading(false);
    }
  }, [noteRead, onOperationFailure]);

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
    const previous: WindowSnapshot | null =
      entries === null
        ? null
        : {
            mode,
            entries,
            intact,
            brokenAtSeq,
            hasOlder,
            possiblyMore,
            unread,
            tailAnchor,
            headStart,
          };
    pageInFlight.current = true;
    setLoading(true);
    try {
      if (mode === 'tail') {
        const answer = await readAuditTail(jumpSeq + 1, PAGE);
        if (isFailure(answer)) {
          noteRead('window', answer);
        } else {
          setEntries(answer.entries);
          setIntact(answer.intact);
          setBrokenAtSeq(answer.brokenAtSeq);
          setHasOlder(answer.hasOlder);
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
        setEntries(answer.entries);
        setIntact(answer.intact);
        setBrokenAtSeq(answer.brokenAtSeq);
        setPossiblyMore(answer.possiblyMore);
        setHeadStart(start);
        setBeforeJump(previous);
        noteRead('window', null);
      }
    } finally {
      pageInFlight.current = false;
      setLoading(false);
    }
  }, [
    brokenAtSeq,
    entries,
    hasOlder,
    headStart,
    intact,
    jumpSeq,
    mode,
    noteRead,
    possiblyMore,
    tailAnchor,
    unread,
  ]);

  const restore = useCallback(() => {
    if (beforeJump === null) {
      return;
    }
    setEntries(beforeJump.entries);
    setIntact(beforeJump.intact);
    setBrokenAtSeq(beforeJump.brokenAtSeq);
    setHasOlder(beforeJump.hasOlder);
    setPossiblyMore(beforeJump.possiblyMore);
    setUnread(beforeJump.unread);
    setTailAnchor(beforeJump.tailAnchor);
    setHeadStart(beforeJump.headStart);
    setBeforeJump(null);
  }, [beforeJump]);

  const switchMode = useCallback((next: ChainMode) => {
    setEntries(null);
    setUnread(false);
    setTailAnchor(null);
    setHeadStart(0);
    setMode(next);
  }, []);

  return {
    mode,
    entries,
    intact,
    brokenAtSeq,
    hasOlder,
    possiblyMore,
    unread,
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
