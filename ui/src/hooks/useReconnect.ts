// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useEffect, useRef, useState } from 'react';
import type { Failure } from '../api/api';
import { probeHealth } from '../api/health';

/**
 * How long an operator waits between probes while the platform is restarting: one second, then doubling, up
 * to the cap. The cap matters more than the start: an upgrade that takes minutes must not leave a tab
 * hammering a socket every second, and the restart this console is built to survive is minutes, not seconds.
 */
export const FIRST_DELAY_MILLIS = 1_000;
export const MAX_DELAY_MILLIS = 10_000;

/** The wait before probe number `attempt` (zero-based): 1 s, 2 s, 4 s, 8 s, then 10 s for as long as it takes. */
export function backoffDelay(attempt: number): number {
  return Math.min(FIRST_DELAY_MILLIS * 2 ** Math.max(0, attempt), MAX_DELAY_MILLIS);
}

export interface Reconnect {
  /** At least one read says the console could not reach the platform, so the wait is running. */
  reconnecting: boolean;
  /** Probes that have failed since the wait started; zero until the first one does. */
  attempt: number;
}

/**
 * The console's half of "a restart nobody notices": it waits out an unreachable platform and says so, and it
 * stops waiting the moment a probe is answered.
 *
 * <p>What it does not do is decide what "unreachable" means - `ui/src/api/core.ts` already made that
 * distinction at the only boundary that can (no answer versus 401), and this hook reads that classification
 * rather than inventing a second one. A `credentials` failure is therefore never waited out: a signed-out
 * operator goes back to the sign-in gate, which is a real answer, not a platform that is momentarily gone.
 *
 * <p>The probe and the recovery callback are held in refs so that the wait is keyed only by the condition
 * itself. Keying it by the callback's identity would restart the backoff on every render of the shell that
 * owns it.
 */
export function useReconnect(props: {
  failures: Record<string, Failure>;
  onRecovered: () => void;
  probe?: () => Promise<boolean>;
}): Reconnect {
  const down = Object.values(props.failures).some((failure) => failure.kind === 'unreachable');
  const [attempt, setAttempt] = useState(0);
  const recovered = useRef(props.onRecovered);
  recovered.current = props.onRecovered;
  const probe = useRef(props.probe ?? probeHealth);
  probe.current = props.probe ?? probeHealth;

  useEffect(() => {
    if (!down) {
      setAttempt(0);
      return;
    }
    let cancelled = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const waitThenProbe = (n: number): void => {
      timer = setTimeout(() => {
        void (async () => {
          let up = false;
          try {
            up = await probe.current();
          } catch {
            // A probe that throws counts as a failed probe: keep backing off rather than stopping the wait.
            up = false;
          }
          if (cancelled) {
            return;
          }
          if (up) {
            setAttempt(0);
            recovered.current();
            return;
          }
          setAttempt(n + 1);
          waitThenProbe(n + 1);
        })();
      }, backoffDelay(n));
    };
    waitThenProbe(0);
    return () => {
      cancelled = true;
      if (timer !== undefined) {
        clearTimeout(timer);
      }
    };
  }, [down]);

  return { reconnecting: down, attempt };
}
