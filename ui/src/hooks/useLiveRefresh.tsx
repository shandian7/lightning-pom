// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Grid, Tooltip, Typography } from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import { when, whenShort } from '../utils/time';
import { t } from '../i18n/i18n';

/** How often a screen with work in flight re-reads while it is visible. */
export const LIVE_POLL_MILLIS = 5_000;

/** A reading older than this is marked as possibly stale. */
export const LIVE_STALE_AFTER_MILLIS = 30_000;

export type LiveReading = {
  /**
   * Read now. If a read is already in flight, one more pass is queued behind it and this resolves when that
   * pass is done — a caller that just changed something on the server must not be handed an answer that
   * predates the change, and must not be silently dropped either.
   */
  refresh: () => Promise<void>;
  /** When the last *successful* read finished; null before the first one. */
  lastReadAt: Date | null;
  /** True when nothing has been read successfully for LIVE_STALE_AFTER_MILLIS. */
  stale: boolean;
};

export type LiveRefreshOptions = {
  /** Poll every `pollMillis` while true and the tab is visible. */
  active?: boolean | undefined;
  /** Run the initial read again whenever this value changes. */
  subject?: string | null | undefined;
  /** A smaller read for interval ticks; mount, focus and manual refresh still use `read`. */
  pollRead?: (() => Promise<boolean>) | undefined;
  /** Interval between poll reads. Defaults to `LIVE_POLL_MILLIS`. */
  pollMillis?: number | undefined;
};

type RefreshPass = 'full' | 'poll';

/**
 * The reads on these screens are pulled, not pushed: no screen has a stream that tells it the ledger or the
 * command mirror moved. So the console does the two cheap things instead of a blind clock - it reads again when
 * the operator comes back to the window or the tab, and it polls only while the screen is watching work that is
 * still in flight. A settled screen has no reason to ask again, and a hidden tab is not being looked at.
 *
 * The read itself stays in the screen: this hook owns when to ask and how old the answer is, not what to fetch.
 * The read reports whether it succeeded, because these screens hand a refusal to their own failure slot and
 * return normally — a hook that stamped every return would mark a failed read as fresh, and with the control
 * plane down the "possibly stale" warning could then never appear.
 */
export function useLiveRefresh(
  read: () => Promise<boolean>,
  options: LiveRefreshOptions = {},
): LiveReading {
  const active = options.active === true;
  const subject = options.subject ?? null;
  const pollMillis = options.pollMillis ?? LIVE_POLL_MILLIS;
  const readRef = useRef(read);
  readRef.current = read;
  const pollReadRef = useRef(options.pollRead);
  pollReadRef.current = options.pollRead;

  const [lastReadAt, setLastReadAt] = useState<Date | null>(null);
  const [stale, setStale] = useState(false);
  // A read is running, so the old answer is being replaced rather than merely old. Returning to a hidden
  // tab starts a refresh immediately; without this flag the "possibly stale" tag flashed for as long as
  // that read took, and a successful read then erased it a moment later.
  const [refreshing, setRefreshing] = useState(false);
  const inFlight = useRef<Promise<void> | null>(null);
  const queued = useRef<RefreshPass | null>(null);
  const mounted = useRef(true);
  const staleTimer = useRef<ReturnType<typeof setTimeout> | null>(null);

  const pass = useCallback(async (kind: RefreshPass) => {
    const reader = kind === 'poll' ? (pollReadRef.current ?? readRef.current) : readRef.current;
    let succeeded = false;
    try {
      succeeded = await reader();
    } catch {
      // A read that throws is a failed read: keep the previous stamp and let the screen's own slot show it.
      succeeded = false;
    }
    if (!mounted.current || !succeeded) {
      // A failed read leaves the previous stamp alone and lets the stale timer keep running: the answer on
      // screen is exactly as old as it was, and saying otherwise is the one thing this hook must not do.
      return;
    }
    setLastReadAt(new Date());
    setStale(false);
    if (staleTimer.current !== null) {
      clearTimeout(staleTimer.current);
    }
    staleTimer.current = setTimeout(() => {
      if (mounted.current) {
        setStale(true);
      }
    }, LIVE_STALE_AFTER_MILLIS);
  }, []);

  const run = useCallback(
    (initial: RefreshPass): Promise<void> => {
      if (inFlight.current !== null) {
        // A full refresh is newer than any poll. Poll ticks during an existing pass are redundant:
        // the pass already in flight will leave the screen with a newer answer than the tick asked for.
        if (initial === 'full') {
          queued.current = 'full';
        }
        return inFlight.current;
      }
      const promise = (async () => {
        setRefreshing(true);
        try {
          let next: RefreshPass | null = initial;
          while (next !== null && mounted.current) {
            queued.current = null;
            await pass(next);
            next = queued.current;
          }
        } finally {
          inFlight.current = null;
          if (mounted.current) {
            setRefreshing(false);
          }
        }
      })();
      inFlight.current = promise;
      return promise;
    },
    [pass],
  );

  const refresh = useCallback(() => run('full'), [run]);
  const poll = useCallback(() => run(pollReadRef.current === undefined ? 'full' : 'poll'), [run]);

  // The first read lives here rather than in every screen: mount, the screen coming back into view, and a
  // change of subject (another machine) all mean the reading on screen is not about what the operator sees.
  useEffect(() => {
    void refresh();
    const reread = () => void refresh();
    const onVisibility = () => {
      if (document.visibilityState === 'visible') {
        void refresh();
      }
    };
    window.addEventListener('focus', reread);
    document.addEventListener('visibilitychange', onVisibility);
    return () => {
      window.removeEventListener('focus', reread);
      document.removeEventListener('visibilitychange', onVisibility);
    };
  }, [refresh, subject]);

  // Poll only while the screen has work in flight. There is no reason to ask a screen that is showing a
  // settled answer, and a hidden tab is not being looked at.
  useEffect(() => {
    if (!active) {
      return undefined;
    }
    const tick = () => {
      if (document.visibilityState === 'visible') {
        void poll();
      }
    };
    const timer = setInterval(tick, pollMillis);
    return () => clearInterval(timer);
  }, [active, poll, pollMillis]);

  // The timer belongs to the reading, not to the screen: unmounting must not leave it to fire into a hook that
  // no longer exists, and a read that settles after unmount must not schedule a new one nobody will clear.
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
      if (staleTimer.current !== null) {
        clearTimeout(staleTimer.current);
        staleTimer.current = null;
      }
    };
  }, []);

  // "Possibly stale" is suppressed while a read is resolving it: the screen is already showing an
  // in-flight state, and the warning would appear and vanish within the same second.
  return { refresh, lastReadAt, stale: stale && !refreshing };
}

/**
 * The reading's age, next to the refresh button: when it was taken, or a warning that it may be old. Below the
 * tablet breakpoint the seconds are dropped from the stamp - the card header it rides in is the tightest row
 * on the screen, and the minute is as much precision as an operator acts on there.
 */
export function ReadStamp(props: { lastReadAt: Date | null; stale: boolean }) {
  const narrow = Grid.useBreakpoint().md === false;
  if (props.lastReadAt === null) {
    return null;
  }
  const at = narrow
    ? whenShort(props.lastReadAt.toISOString())
    : when(props.lastReadAt.toISOString());
  return (
    // The full timestamp rides on hover: the visible stamp is the short form, the tooltip carries the
    // exact instant so a hand-over conversation can quote it.
    <Tooltip title={when(props.lastReadAt.toISOString())}>
      <Typography.Text type={props.stale ? 'warning' : 'secondary'} className="lp-read-stamp">
        {props.stale ? t('common.readStale', { at }) : t('common.readAt', { at })}
      </Typography.Text>
    </Tooltip>
  );
}
