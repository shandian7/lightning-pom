// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useRef } from 'react';
import type { CommandRunStatus, Failure } from '../api/api';
import { isTerminal } from '../api/runs';

interface PollableRun {
  status: string;
  events: ReadonlyArray<{ sequence: number }>;
}

/**
 * Self-scheduling polling for one command or script run. The next ask exists only after the previous answer
 * was handled; a hidden tab stops polling and the visibility listener resumes the pending ask. Leaving the
 * component stops the timer so it cannot write into a replaced panel.
 */
export function useRunPolling<T extends PollableRun>(options: {
  load: (runId: string, after: number) => Promise<T | Failure>;
  onFailure: (failure: Failure | null) => void;
  onResult: (result: T) => void;
  isLive?: () => boolean;
  resetKey?: unknown;
}) {
  const mounted = useRef(true);
  const pollTimer = useRef<number | null>(null);
  const pendingPoll = useRef<{ runId: string; after: number } | null>(null);
  const latest = useRef(options);
  latest.current = options;

  const clearPoll = useCallback(() => {
    if (pollTimer.current !== null) {
      window.clearTimeout(pollTimer.current);
      pollTimer.current = null;
    }
    pendingPoll.current = null;
  }, []);

  useEffect(() => {
    clearPoll();
  }, [clearPoll, options.resetKey]);

  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  const pollRun = useCallback(async (runId: string, after = 0) => {
    if (pollTimer.current !== null) {
      window.clearTimeout(pollTimer.current);
      pollTimer.current = null;
    }
    pendingPoll.current = null;
    const answer = await latest.current.load(runId, after);
    if (!mounted.current || (latest.current.isLive !== undefined && !latest.current.isLive())) {
      return;
    }
    if (answer === null || typeof answer !== 'object' || !('status' in answer)) {
      latest.current.onFailure(answer as Failure);
      return;
    }
    latest.current.onFailure(null);
    latest.current.onResult(answer);
    if (!isTerminal(answer.status as CommandRunStatus)) {
      const last = answer.events.at(-1);
      const nextAfter = last ? last.sequence : after;
      pendingPoll.current = { runId, after: nextAfter };
      if (document.visibilityState === 'visible' && pollTimer.current === null) {
        pollTimer.current = window.setTimeout(() => {
          pollTimer.current = null;
          const pending = pendingPoll.current;
          pendingPoll.current = null;
          if (pending) void pollRun(pending.runId, pending.after);
        }, 1_000);
      }
    }
  }, []);

  useEffect(() => {
    const onVisibility = () => {
      if (
        document.visibilityState === 'visible' &&
        pendingPoll.current !== null &&
        pollTimer.current === null
      ) {
        const pending = pendingPoll.current;
        pendingPoll.current = null;
        void pollRun(pending.runId, pending.after);
      }
    };
    document.addEventListener('visibilitychange', onVisibility);
    return () => {
      document.removeEventListener('visibilitychange', onVisibility);
      clearPoll();
    };
  }, [clearPoll, pollRun]);

  return pollRun;
}
