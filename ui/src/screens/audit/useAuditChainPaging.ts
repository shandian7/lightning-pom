// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback } from 'react';
import {
  isFailure,
  readAuditPage,
  readAuditTail,
  type AuditEntry,
  type Failure,
} from '../../api/api';
import { appendNewer, appendOlder, type ChainWindow } from './auditChainWindow';
import { PAGE } from './chainReading';

/** The answer when the window holds no row to derive a cursor from; the server's Long.MAX_VALUE is not invented. */
const NO_CURSOR = {
  kind: 'unknown',
  code: null,
  message: { key: 'chain.noCursor' },
  detail: { key: 'common.noRequestSent' },
} as const satisfies Failure;

/**
 * Older/newer page loading for the audit window. Both read through the live rows ref (a refresh can land
 * between the click and the request), guard against overlapping page requests, and fold the answer into
 * the shared window state instead of replacing it.
 */
export function useAuditChainPaging(options: {
  entriesRef: { current: AuditEntry[] | null };
  pageInFlight: { current: boolean };
  noteRead: (key: 'window' | 'health', failure: Failure | null) => void;
  onOperationFailure: (failure: Failure) => void;
  setWindow: (update: ChainWindow | ((current: ChainWindow) => ChainWindow)) => void;
  setLoading: (loading: boolean) => void;
}) {
  const { entriesRef, pageInFlight, noteRead, onOperationFailure, setWindow, setLoading } = options;

  const loadOlder = useCallback(async () => {
    const held = entriesRef.current;
    if (held === null || held.length === 0) {
      onOperationFailure(NO_CURSOR);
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
        setWindow((current) => ({
          ...current,
          entries: appendOlder(current.entries, answer.entries),
          intact: answer.intact,
          brokenAtSeq: answer.brokenAtSeq,
          hasOlder: answer.hasOlder,
        }));
        noteRead('window', null);
      }
    } finally {
      pageInFlight.current = false;
      setLoading(false);
    }
  }, [entriesRef, noteRead, onOperationFailure, pageInFlight, setLoading, setWindow]);

  const loadNext = useCallback(async () => {
    const held = entriesRef.current;
    if (held === null || held.length === 0) {
      onOperationFailure(NO_CURSOR);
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
        setWindow((current) => ({
          ...current,
          entries: appendNewer(current.entries, answer.entries, newest),
          intact: answer.intact,
          brokenAtSeq: answer.brokenAtSeq,
          possiblyMore: answer.possiblyMore,
        }));
        noteRead('window', null);
      }
    } finally {
      pageInFlight.current = false;
      setLoading(false);
    }
  }, [entriesRef, noteRead, onOperationFailure, pageInFlight, setLoading, setWindow]);

  return { loadOlder, loadNext };
}
