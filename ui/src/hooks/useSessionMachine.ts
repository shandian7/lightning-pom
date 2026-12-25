// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useRef, useState } from 'react';
import {
  acceptInvitation,
  isFailure,
  readSession,
  rotatePassword,
  signIn,
  signOut,
  unreachableFailure,
  verifyMfaCode,
  type Failure,
  type Principal,
  type SignInCredentials,
} from '../api/api';
import type { Reporter } from '../components/FailureAlert';
import type { VerifyOutcome } from '../screens/me/VerifyMfaCard';
import { takeOidcBindMarker } from '../screens/me/oidcBindFlow';

/** The whole life of one session, as the shell draws it. */
export type Screen =
  | { stage: 'checking' }
  | { stage: 'signedOut' }
  | { stage: 'signedIn'; who: Principal }
  // Two ways onto the same card, and they are not the same fact: one says the password was never the
  // operator's own, the other says it was taken away underneath them while they worked.
  | { stage: 'mustRotate'; who: Principal; why: 'owed' | 'refused' }
  // The session is real but confined to the enrollment routes until a code is confirmed.
  | { stage: 'mustEnrollMfa'; who: Principal }
  // An OIDC sign-in proved the person; the session is confined to the verification route until the code is proved.
  | { stage: 'mustVerifyMfa'; who: Principal };

/** The states the sign-in gate draws a card for; `checking` and `signedIn` are the shell's own. */
export type GateScreen = Exclude<Screen, { stage: 'checking' } | { stage: 'signedIn' }>;

/**
 * What the shell and the cards need from a session. Every transition is here rather than in the tree: the
 * password-rotated and mid-session-refused cases look the same on screen but arrive from different answers,
 * and the alerts have to travel with the switch, which is why `report` also moves the screen.
 */
export interface SessionMachine {
  screen: Screen;
  failures: Record<string, Failure>;
  busy: boolean;
  inviteCode: string | null;
  /** The last tenant opened in this tab; used only to prefill password sign-in after sign-out. */
  lastTenant: string | null;
  /** The bind callback landed on `/?oidc=bound`: a one-shot success the shell shows above the console. */
  oidcBound: boolean;
  report: Reporter;
  clearFailures: () => void;
  /**
   * Drops the slots whose answer was "no answer". A restart ends every wait it started, and the reads that
   * failed during it are stale rather than refused; the slots that carry a real answer stay where they are.
   */
  clearUnreachable: () => void;
  /**
   * Replays the `/session` read once the platform answers again, so a tab whose first probe was lost to the
   * restart comes back to the screen it was on instead of the gate asking for a password it still holds.
   */
  onReconnected: () => Promise<void>;
  dismissOidcBound: () => void;
  onSignIn: (values: SignInCredentials, code?: string) => Promise<'signedIn' | 'mfa' | 'failed'>;
  onRotate: (values: { current: string; next: string }) => Promise<void>;
  onMfaEnrolled: () => Promise<void>;
  onVerifyMfa: (code: string) => Promise<VerifyOutcome>;
  onAcceptInvite: (password: string) => Promise<'signedIn' | 'failed'>;
  onDiscardInvite: () => void;
  onSignOut: () => Promise<void>;
  onTenantChanged: () => Promise<void>;
}

/**
 * The session state machine, extracted from the console shell: the probe, the five landing rules, the two
 * ways a session can come to owe a password change, the sign-in challenge and its second half, the
 * invitation, the tenant switch that moves the session rather than the screen, and the per-read alert slots
 * that these transitions report into.
 */
const LAST_TENANT_KEY = 'lightningpom.lastTenant';

function readLastTenant(): string | null {
  try {
    const value = window.sessionStorage.getItem(LAST_TENANT_KEY)?.trim();
    return value ? value : null;
  } catch {
    return null;
  }
}

export function useSessionMachine(): SessionMachine {
  const [screen, setScreen] = useState<Screen>({ stage: 'checking' });
  const [failures, setFailures] = useState<Record<string, Failure>>({});
  const [busy, setBusy] = useState(false);
  const [lastTenant, setLastTenant] = useState<string | null>(readLastTenant);
  const [oidcBound, setOidcBound] = useState(false);
  /**
   * An invitation arrives as a query parameter, because there is no signed-in state to put it in: the link is
   * the whole message. It is read once on mount and cleared from the URL when it stops being useful, so a
   * reload after signing in does not open the same invitation form again.
   */
  const [inviteCode, setInviteCode] = useState<string | null>(() => {
    const value = new URLSearchParams(window.location.search).get('code');
    return value === null || value.trim().length === 0 ? null : value.trim();
  });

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
    try {
      window.sessionStorage.setItem(LAST_TENANT_KEY, tenant);
    } catch {
      // A blocked storage API must not prevent sign-in; the in-memory value still serves this tab.
    }
  }, []);

  /**
   * Where a successful session lands. Password rotation comes first because its guard is the narrower one; the
   * MFA flag is read live from the server, so a session whose roles gained the requirement while it was open
   * arrives here on the next `/session` read.
   */
  const landing = useCallback(
    (who: Principal): Screen =>
      who.passwordChangeRequired
        ? { stage: 'mustRotate', who, why: 'owed' }
        : who.mfaVerifyRequired === true
          ? { stage: 'mustVerifyMfa', who }
          : who.mfaEnrollmentRequired === true
            ? { stage: 'mustEnrollMfa', who }
            : { stage: 'signedIn', who },
    [],
  );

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
    const params = new URLSearchParams(window.location.search);
    const outcome = params.get('oidc');
    if (outcome === 'bound') {
      takeOidcBindMarker();
      setOidcBound(true);
      window.history.replaceState({}, '', window.location.pathname);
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
      window.history.replaceState({}, '', window.location.pathname);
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

  /**
   * The reconnect wait's second half. `clearUnreachable` has already dropped the alerts the restart caused;
   * this re-reads the session itself. A server that still knows the session lands the tab back where it was,
   * a refused one returns to the gate, and an unanswered one only reports - the wait is still running, and
   * throwing away the screen the operator is reading would be a claim the probe did not make.
   */
  const onReconnected = useCallback(async () => {
    try {
      show(await readSession());
    } catch (error) {
      show(unreachableFailure(error));
    }
  }, [show]);

  const onSignIn = useCallback(
    async (values: SignInCredentials, code?: string): Promise<'signedIn' | 'mfa' | 'failed'> => {
      setBusy(true);
      const answer = await signIn(values, code);
      setBusy(false);
      if (!isFailure(answer) && 'mfaRequired' in answer) {
        return 'mfa';
      }
      return show(answer) ? 'signedIn' : 'failed';
    },
    [show],
  );

  const onRotate = useCallback(
    async (values: { current: string; next: string }) => {
      setBusy(true);
      show(await rotatePassword(values.current, values.next));
      setBusy(false);
    },
    [show],
  );

  /**
   * Activation keeps the current session, so the next read is the same session with the flag lifted. A failure
   * here means the session is no longer something the console can vouch for, and the sign-in screen is the only
   * state that claims nothing.
   */
  const onMfaEnrolled = useCallback(async () => {
    const answer = await readSession();
    if (isFailure(answer)) {
      report('session')(answer);
      setScreen({ stage: 'signedOut' });
      return;
    }
    report('session')(null);
    setScreen(landing(answer));
  }, [landing, report]);

  /**
   * One verification attempt. The card names the two refusals it can explain; anything else is reported through
   * the same alert region the rest of the console uses. `MFA_NOT_PENDING` means the session moved on (another tab
   * verified, or it was reset), so the honest answer is another `/session` read rather than a local guess.
   */
  const onVerifyMfa = useCallback(
    async (code: string): Promise<VerifyOutcome> => {
      setBusy(true);
      const refused = await verifyMfaCode(code);
      if (refused !== null) {
        if (refused.code === 'MFA_INVALID') {
          setBusy(false);
          return 'invalid';
        }
        if (refused.code === 'MFA_REPLAYED') {
          setBusy(false);
          return 'replayed';
        }
        report('session')(refused);
        if (refused.code === 'MFA_NOT_PENDING') {
          const answer = await readSession();
          if (isFailure(answer)) {
            setScreen({ stage: 'signedOut' });
          } else {
            setScreen(landing(answer));
          }
        }
        setBusy(false);
        return 'failed';
      }
      const answer = await readSession();
      setBusy(false);
      if (isFailure(answer)) {
        report('session')(answer);
        setScreen({ stage: 'signedOut' });
        return 'failed';
      }
      report('session')(null);
      setScreen(landing(answer));
      return 'ok';
    },
    [landing, report],
  );

  /**
   * Accepting both creates the account and opens the session on the control plane, so the answer is the same
   * Principal every other sign-in returns and the same landing rules apply: an invited OPERATOR meets the MFA
   * enrollment gate before any work route opens. The URL is cleared before the landing so a reload cannot
   * present a secret that has already been spent.
   */
  const onAcceptInvite = useCallback(
    async (password: string): Promise<'signedIn' | 'failed'> => {
      if (inviteCode === null) {
        return 'failed';
      }
      setBusy(true);
      const answer = await acceptInvitation(inviteCode, password);
      setBusy(false);
      if (isFailure(answer)) {
        report('invite')(answer);
        return 'failed';
      }
      report('invite')(null);
      window.history.replaceState({}, '', window.location.pathname);
      setInviteCode(null);
      return show(answer) ? 'signedIn' : 'failed';
    },
    [inviteCode, report, show],
  );

  const onDiscardInvite = useCallback(() => {
    window.history.replaceState({}, '', window.location.pathname);
    setInviteCode(null);
  }, []);

  const onSignOut = useCallback(async () => {
    const refused = await signOut();
    if (refused !== null) {
      // Staying on the signed-in screen is the honest answer: nothing proved the session ended.
      report('session')(refused);
      return;
    }
    report('session')(null);
    setOidcBound(false);
    setScreen({ stage: 'signedOut' });
  }, [report]);

  /**
   * A tenant switch is not a local UI state change: the control plane changes the session id and the
   * caller holds different roles there. Re-read /session so the Principal on screen is the one the
   * server will enforce; the sixth screen is keyed by that tenant, so every card remounts and reads
   * against the tenant it now actually stands in instead of keeping the old tenant's rows.
   *
   * When that re-read fails the old Principal is no longer something this console can vouch for - the
   * server has already moved. The sign-in screen is the only state that claims nothing: the failure
   * alert travels with it, and signing in again re-establishes who the session is now.
   */
  const onTenantChanged = useCallback(async () => {
    if (!show(await readSession())) {
      setScreen({ stage: 'signedOut' });
    }
  }, [show]);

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
    onReconnected,
    dismissOidcBound,
    onSignIn,
    onRotate,
    onMfaEnrolled,
    onVerifyMfa,
    onAcceptInvite,
    onDiscardInvite,
    onSignOut,
    onTenantChanged,
  };
}
