// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useRef, useState } from 'react';
import {
  isFailure,
  readSession,
  unreachableFailure,
  type Failure,
  type Principal,
} from '../api/api';
import { takeOidcBindMarker } from '../screens/me/oidcBindFlow';
import { useSessionActions } from './useSessionActions';
import {
  clearUrlQuery,
  initialInviteCode,
  landingOf,
  oidcCallbackOf,
  readLastTenant,
  storeLastTenant,
  type Screen,
  type SessionMachine,
} from './sessionMachineModel';

export type { GateScreen, Screen, SessionMachine } from './sessionMachineModel';

/**
 * The session state machine, extracted from the console shell: the probe, the five landing rules, the two
 * ways a session can come to owe a password change, the sign-in challenge and its second half, the
 * invitation, the tenant switch that moves the session rather than the screen, and the per-read alert slots
 * that these transitions report into.
 */
export function useSessionMachine(): SessionMachine {
  const [screen, setScreen] = useState<Screen>({ stage: 'checking' });
  const [failures, setFailures] = useState<Record<string, Failure>>({});
  const [busy, setBusy] = useState(false);
  const [lastTenant, setLastTenant] = useState<string | null>(readLastTenant);
  const [oidcBound, setOidcBound] = useState(false);
  const [inviteCode, setInviteCode] = useState<string | null>(initialInviteCode);

  const slots = useRef(new Map<string, (answer: Failure | null) => void>());

  /**
   * One slot per read, not one per screen. Measured with an OBSERVER account on the third screen: the ops page
   * is answered 403 there while the chain page is answered 200, and with a shared slot the successful read
   * erased the refused one's sentence inside the same React batch - the alert region never changed at all, so
   * the operator was left with the empty-reading sentence and no reason. A callback per owner is also what keeps
   * each screen's reload effect stable, since a screen re-reads when the callback it is handed changes.
   */
  const report = useCallback((owner: string) => {
    const known = slots.current.get(owner);
    if (known !== undefined) {
      return known;
    }
    const write = (answer: Failure | null) => {
      setFailures((current) => {
        if (answer === null) {
          if (!(owner in current)) {
            return current;
          }
          const rest = { ...current };
          delete rest[owner];
          return rest;
        }
        return { ...current, [owner]: answer };
      });
      // The code is also a place: an answer that says "this account still owes a password change" means every
      // work route will keep refusing, so staying on the screen that refused is offering the operator a
      // button they cannot press. The rotate card is the one route that is exempt, and the refusal's own
      // sentence travels with it because alerts render there too.
      if (answer?.code === 'PASSWORD_CHANGE_REQUIRED') {
        setScreen((current) =>
          current.stage === 'signedIn'
            ? { stage: 'mustRotate', who: current.who, why: 'refused' }
            : current,
        );
      }
      // A 401 is not a card-sized problem: the session or the credential behind it is gone, so every screen
      // would keep failing on its own refresh. The shell goes back to sign-in once, and the alert explains.
      if (answer?.kind === 'credentials') {
        setScreen((current) =>
          current.stage === 'signedOut' || current.stage === 'checking'
            ? current
            : { stage: 'signedOut' },
        );
      }
    };
    slots.current.set(owner, write);
    return write;
  }, []);

  /** Drops every alert on screen. Switching tabs is the operator saying the old refusals are not what they are looking at. */
  const clearFailures = useCallback(() => {
    setFailures({});
  }, []);

  const clearUnreachable = useCallback(() => {
    setFailures((current) => {
      const kept = Object.entries(current).filter(([, answer]) => answer.kind !== 'unreachable');
      if (kept.length === Object.keys(current).length) {
        return current;
      }
      return Object.fromEntries(kept);
    });
  }, []);

  const dismissOidcBound = useCallback(() => {
    setOidcBound(false);
  }, []);

  const rememberTenant = useCallback((tenant: string) => {
    setLastTenant(tenant);
    storeLastTenant(tenant);
  }, []);

  /**
   * Where a successful session lands. Password rotation comes first because its guard is the narrower one; the
   * MFA flag is read live from the server, so a session whose roles gained the requirement while it was open
   * arrives here on the next `/session` read.
   */
  const landing = useCallback((who: Principal): Screen => landingOf(who), []);

  /**
   * The issuer's callback redirects here with no state of its own, and the reason belongs to the server log. The
   * URL is reduced to one generic sentence and cleared, so a reload does not repeat a failure that already
   * happened - and the password form underneath stays usable.
   *
   * <p>Two flows share that redirect. A refused sign-in has no session and lands on the gate; a refused bind
   * has a live session that must stay signed in, so its sentence is reported without the credentials kind
   * that moves the screen. The bind marker this tab left before departing is what tells the two apart, and a
   * successful bind (`/?oidc=bound`) becomes a one-shot success notice instead of an alert-sized problem.
   */
  useEffect(() => {
    const outcome = oidcCallbackOf(window.location.search);
    if (outcome === 'bound') {
      takeOidcBindMarker();
      setOidcBound(true);
      clearUrlQuery();
      return;
    }
    if (outcome === 'failed') {
      if (takeOidcBindMarker()) {
        report('oidc')({
          kind: 'unknown',
          code: 'OIDC_FAILED',
          message: { key: 'me.oidc.bindFailed' },
        });
      } else {
        report('oidc')({
          kind: 'credentials',
          code: 'OIDC_FAILED',
          message: { key: 'signIn.oidcFailed' },
        });
      }
      clearUrlQuery();
    }
  }, [report]);

  useEffect(() => {
    readSession()
      .then((answer) => {
        if (isFailure(answer)) {
          // A 401 on this probe is the normal first paint, not news; anything else is worth showing,
          // because it means the console is being looked at while the control plane cannot answer.
          report('session')(answer.kind === 'credentials' ? null : answer);
          setScreen({ stage: 'signedOut' });
          return;
        }
        rememberTenant(answer.tenant);
        setScreen(landing(answer));
      })
      .catch((error: unknown) => {
        // A read that rejects instead of answering is the same fact as an unanswered fetch: report it and
        // claim nothing, rather than leaving the shell on `checking` forever.
        report('session')(unreachableFailure(error));
        setScreen({ stage: 'signedOut' });
      });
  }, [landing, rememberTenant, report]);

  const show = useCallback(
    (answer: Principal | Failure) => {
      if (isFailure(answer)) {
        report('session')(answer);
        return false;
      }
      report('session')(null);
      rememberTenant(answer.tenant);
      setScreen(landing(answer));
      return true;
    },
    [landing, rememberTenant, report],
  );

  const actions = useSessionActions({
    inviteCode,
    setInviteCode,
    report,
    show,
    landing,
    setScreen,
    setBusy,
    setOidcBound,
  });

  return {
    screen,
    failures,
    busy,
    inviteCode,
    lastTenant,
    oidcBound,
    report,
    clearFailures,
    clearUnreachable,
    dismissOidcBound,
    ...actions,
  };
}
