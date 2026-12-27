// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * The caller's own account: what happened to it on the chain, and its second factor. This is the one audit
 * read that asks no permission, and the secret the enrollment route mints is the only one this module ever
 * hands back.
 */

import { checkRecord, requestBody } from './contract';
import {
  answered,
  call,
  classify,
  isFailure,
  jsonOrFail,
  noContent,
  post,
  type Failure,
} from './core';

/**
 * One recorded fact about this account. This is the one audit read that asks no permission, and the rotate card
 * is why: the reset that caused the card is otherwise recorded only in a chain the card's own session is refused.
 */
export interface OwnEvent {
  seq: number;
  occurredAtEpochMillis: number;
  /** The vocabulary the platform writes, e.g. `identity.password.reset`. */
  action: string;
  detail: string;
  /** The doing account's id as text. */
  actor: string;
  /** null when this deployment no longer has a name for that id; the event itself still counts. */
  actorDisplayName: string | null;
}

export interface OwnTrail {
  /** Newest first, at most fifty rows - the read's own bound, so the list renders what came back. */
  events: OwnEvent[];
  /** The chain rows the walk looked at, not only the ones it kept. */
  eventsRead: number;
  /**
   * false means the walk stopped before the chain's beginning - and the walk starts at the newest end,
   * so an older event can be missing rather than absent. "I did not reach it" is not "nobody did it", which is
   * the whole difference between the two sentences this page shows when it finds no reset row.
   */
  complete: boolean;
}

/**
 * The action the platform writes when an administrator replaces somebody's password. The card below matches on
 * this literal because it is the contract's vocabulary, not a sentence to be recognised in text.
 */
export const PASSWORD_RESET_ACTION = 'identity.password.reset';

/**
 * The two actions the platform writes when an account is brought into existence. Both spell their target
 * {@code user/<login name>} - the second id space on the chain - which is exactly why the own-trail read must
 * match that space too: an account that owes a password change can then read who handed it the first password.
 * The bootstrap row is written by the deployment itself, so its actor is the text {@code system}, not an id.
 */
export const ACCOUNT_CREATE_ACTION = 'identity.user.create';
export const BOOTSTRAP_ACTION = 'identity.bootstrap';

export async function readOwnEvents(): Promise<OwnTrail | Failure> {
  const response = await call('/api/v1/me/events');
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return body as OwnTrail;
}

/**
 * The caller's own second factor. The secret is returned only by the enrollment route that generates it; no read
 * exposes it again, and the stored form is sealed.
 */
export interface MfaStatus {
  enrolled: boolean;
  pending: boolean;
  required: boolean;
}

export interface MfaEnrollment {
  secret: string;
  otpauthUri: string;
}

export async function readOwnMfa(): Promise<MfaStatus | Failure> {
  const response = await call('/api/v1/session/mfa');
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return checkRecord<MfaStatus>('MfaStatusView', body);
}

export async function beginMfaEnrollment(signal?: AbortSignal): Promise<MfaEnrollment | Failure> {
  const response = await post(
    '/api/v1/session/mfa/enroll',
    {},
    signal === undefined ? undefined : { signal },
  );
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return checkRecord<MfaEnrollment>('MfaEnrollmentView', body);
}

export async function confirmMfaEnrollment(code: string): Promise<true | Failure> {
  return noContent(await post('/api/v1/session/mfa/activate', requestBody('Code', { code })));
}

export async function disableMfa(code: string): Promise<true | Failure> {
  return noContent(await post('/api/v1/session/mfa/disable', requestBody('Code', { code })));
}

/**
 * The explicit binding door: the external identity is written to the account this session
 * already proved, never to an account a claim names. Privileged accounts are never auto-bound, so this is
 * their only way onto enterprise sign-in. The answer is the issuer URL the browser must navigate to; the
 * flow itself lives in the session, and the callback lands back on `/?oidc=bound` or `/?oidc=failed`.
 */
export interface OidcBindStart {
  redirectUrl: string;
}

export async function beginOidcBind(): Promise<OidcBindStart | Failure> {
  const response = await post('/api/v1/me/oidc-bind', {});
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return checkRecord<OidcBindStart>('BindStart', body);
}
