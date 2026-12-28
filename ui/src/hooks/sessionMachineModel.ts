// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { Failure, Principal, SignInCredentials } from '../api/api';
import type { Reporter } from '../components/FailureAlert';
import type { VerifyOutcome } from '../screens/me/VerifyMfaCard';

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

const LAST_TENANT_KEY = 'lightningpom.lastTenant';

/** The last tenant this tab signed in to, or null when storage is empty or blocked. */
export function readLastTenant(): string | null {
  try {
    const value = window.sessionStorage.getItem(LAST_TENANT_KEY)?.trim();
    return value ? value : null;
  } catch {
    return null;
  }
}

/** Remembers the tenant for this tab only; blocked storage must not prevent sign-in. */
export function storeLastTenant(tenant: string): void {
  try {
    window.sessionStorage.setItem(LAST_TENANT_KEY, tenant);
  } catch {
    // A blocked storage API must not prevent sign-in; the in-memory value still serves this tab.
  }
}

/**
 * An invitation arrives as a query parameter, because there is no signed-in state to put it in: the link is
 * the whole message. It is read once on mount and cleared from the URL when it stops being useful, so a
 * reload after signing in does not open the same invitation form again.
 */
export function initialInviteCode(): string | null {
  const value = new URLSearchParams(window.location.search).get('code');
  return value === null || value.trim().length === 0 ? null : value.trim();
}

/**
 * Where a successful session lands. Password rotation comes first because its guard is the narrower one; the
 * MFA flag is read live from the server, so a session whose roles gained the requirement while it was open
 * arrives here on the next `/session` read.
 */
export function landingOf(who: Principal): Screen {
  if (who.passwordChangeRequired) {
    return { stage: 'mustRotate', who, why: 'owed' };
  }
  if (who.mfaVerifyRequired === true) {
    return { stage: 'mustVerifyMfa', who };
  }
  if (who.mfaEnrollmentRequired === true) {
    return { stage: 'mustEnrollMfa', who };
  }
  return { stage: 'signedIn', who };
}

/** The `?oidc=` outcome of an issuer callback, if this page load is one. */
export type OidcCallback = 'bound' | 'failed' | 'none';

export function oidcCallbackOf(search: string): OidcCallback {
  const outcome = new URLSearchParams(search).get('oidc');
  return outcome === 'bound' || outcome === 'failed' ? outcome : 'none';
}

/** Clears query parameters and hash from the address bar without reloading. */
export function clearUrlQuery(): void {
  window.history.replaceState({}, '', window.location.pathname);
}
