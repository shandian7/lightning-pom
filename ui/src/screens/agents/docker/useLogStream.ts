// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useRef, useState } from 'react';
import type { Failure, LogStreamEvent } from '../../../api/api';

/** The pane stops appending long before the DOM does: half a megabyte of log is more than a screen holds usefully. */
export const DISPLAY_LIMIT = 512 * 1024;

type TerminalState = { kind: 'closed' | 'failed'; reason: string } | null;

/**
 * One followed log stream's state: text chunks capped at {@link DISPLAY_LIMIT}, the terminal line, the
 * running flag and the abort handle. Callers own the target selection and pass the route call that opens
 * the stream; unmounting or stopping aborts the body, which sends the machine the cancel frame.
 */
export function useLogStream(onFailure: (failure: Failure) => void) {
  const [text, setText] = useState('');
  const [terminal, setTerminal] = useState<TerminalState>(null);
  const [running, setRunning] = useState(false);
  const abortRef = useRef<AbortController | null>(null);

  useEffect(() => {
    return () => abortRef.current?.abort();
  }, []);

  const onEvent = useCallback((event: LogStreamEvent) => {
    if (event.kind === 'text') {
      setText((current) => {
        const next = current + event.text;
        return next.length > DISPLAY_LIMIT ? next.slice(next.length - DISPLAY_LIMIT) : next;
      });
      return;
    }
    setTerminal({ kind: event.kind, reason: event.reason });
  }, []);

  const stop = useCallback(() => {
    abortRef.current?.abort();
    abortRef.current = null;
    setRunning(false);
  }, []);

  const start = useCallback(
    async (
      open: (
        signal: AbortSignal,
        onEvent: (event: LogStreamEvent) => void,
      ) => Promise<Failure | null>,
    ) => {
      abortRef.current?.abort();
      const controller = new AbortController();
      abortRef.current = controller;
      setText('');
      setTerminal(null);
      setRunning(true);
      const failure = await open(controller.signal, onEvent);
      if (controller.signal.aborted) {
        return;
      }
      abortRef.current = null;
      setRunning(false);
      if (failure !== null) {
        onFailure(failure);
      }
    },
    [onEvent, onFailure],
  );

  return { text, terminal, running, start, stop };
}
