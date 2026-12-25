// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * The browser-side marker of a started bind flow. The issuer's callback answers the same `/?oidc=failed`
 * redirect for a refused sign-in and a refused bind, but the two landings are different facts: a sign-in
 * failure has no session, a bind failure has a live one that must not be kicked to the sign-in gate. The
 * marker is how the shell tells them apart. It lives in sessionStorage because the flow leaves and returns
 * in this same tab, and it expires with the server's own pending-flow window (OidcFlow TTL, ten minutes) so
 * an abandoned start cannot mislabel a later sign-in failure.
 */
const MARKER_KEY = 'lightningpom-oidc-bind';
const MARKER_TTL_MILLIS = 10 * 60 * 1000;

export function markOidcBindStarted(): void {
  window.sessionStorage.setItem(MARKER_KEY, String(Date.now()));
}

export function clearOidcBindMarker(): void {
  window.sessionStorage.removeItem(MARKER_KEY);
}

/** Consumes the marker: true only when this tab started a bind flow inside the pending-flow window. */
export function takeOidcBindMarker(): boolean {
  const raw = window.sessionStorage.getItem(MARKER_KEY);
  clearOidcBindMarker();
  if (raw === null) {
    return false;
  }
  const started = Number(raw);
  return Number.isFinite(started) && Date.now() - started <= MARKER_TTL_MILLIS;
}

/** The whole-page handoff to the issuer; the flow itself lives in the session, not in this page. */
export function goToIssuer(url: string): void {
  window.location.assign(url);
}
