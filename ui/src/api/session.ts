// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * The session: who this console is, how a sign-in opens it, and the three answers that are not failures at
 * all - an owed password change, an owed enrollment, and an OIDC session that still owes its six-digit code.
 */

import { checkRecord, requestBody } from './contract';
import { answered, call, classify, isFailure, jsonOrFail, post, type Failure } from './core';

export interface Principal {
  id: string;
  tenant: string;
  roles: string[];
  /** The account's display name when set, else its login name; null lets the UI fall back to the id. */
  displayName?: string | null;
  passwordChangeRequired: boolean;
  /** A confirmed second factor. Absent in older fixtures, so callers compare with `=== true`. */
  mfaEnrolled?: boolean;
  /** The session exists but is confined to the enrollment routes until a code is confirmed. */
  mfaEnrollmentRequired?: boolean;
  /** An OIDC sign-in proved the person but still owes the six-digit code before work routes open. */
  mfaVerifyRequired?: boolean;
}

/** Password sign-in keeps the tenant through the MFA second step and the CSRF retry. */
export interface SignInCredentials {
  loginName: string;
  password: string;
  tenant?: string;
}

export async function readSession(): Promise<Principal | Failure> {
  const response = await call('/api/v1/session');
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
  return checkRecord<Principal>('OperatorView', body);
}

/** Whether the sign-in screen should draw the external-issuer button, and what to call it. */
export interface OidcStatus {
  enabled: boolean;
  displayName: string;
}

export async function readOidcStatus(): Promise<OidcStatus | Failure> {
  const response = await call('/api/v1/oidc/status');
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
  return checkRecord<OidcStatus>('StatusView', body);
}

/**
 * Public sign-in choices. This is deployment configuration, never an account's membership list. The reserved
 * standalone entry (`standalone: true`) carries no display name - the client renders it in the operator's
 * locale; configured entries always carry one.
 */
export interface LoginTenant {
  tenant: string;
  displayName: string | null;
  standalone?: boolean;
}

export interface LoginTenantsView {
  tenants: LoginTenant[];
}

export async function readLoginTenants(): Promise<LoginTenantsView | Failure> {
  const response = await call('/api/v1/login/tenants');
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
  const view = checkRecord<LoginTenantsView>('LoginTenantsView', body);
  return {
    tenants: view.tenants.map((tenant) => checkRecord<LoginTenant>('LoginTenantView', tenant)),
  };
}

/**
 * The second half of an OIDC sign-in. The session already exists but is confined by the guard; a 204 means the
 * marker is gone and the next `/session` read is the normal console.
 */
export async function verifyMfaCode(code: string): Promise<Failure | null> {
  const response = await post('/api/v1/session/mfa/verify', requestBody('Code', { code }));
  if (isFailure(response)) {
    return response;
  }
  if (response.status === 204) {
    return null;
  }
  return classify(response, await answered(response));
}

/**
 * A 403 here cannot be "the role may not do this": every authenticated answer at this route is a 200 or a 401,
 * so the only way to be refused is that the token did not pair with this session. The code names that case, so
 * the second submission happens only when it applies - and an answer carrying no code still gets the recovery
 * by status, because that is all such an answer says.
 *
 * <p>{@code MFA_REQUIRED} is not a failure: the password was right and the account has a confirmed factor. It is
 * returned as a distinct outcome so the card can ask for the code and re-submit the same credentials with it.
 * The password is kept in the card's own state for that second step; the server verifies it again.
 */
export interface MfaChallenge {
  mfaRequired: true;
}

export async function signIn(
  credentials: SignInCredentials,
  code?: string,
): Promise<Principal | MfaChallenge | Failure> {
  const tenant = credentials.tenant?.trim();
  const payload = requestBody('LoginRequest', {
    loginName: credentials.loginName,
    password: credentials.password,
    ...(tenant ? { tenant } : {}),
    ...(code === undefined ? {} : { code }),
  });
  const first = await post('/api/v1/login', payload);
  if (isFailure(first)) {
    return first;
  }
  if (first.ok) {
    // The sign-in answer is the most load-bearing record in the console: every screen reads `id`, `tenant`
    // and `roles` from it, and it used to be the only one cast without the generated guard.
    const body = await jsonOrFail(first);
    if (isFailure(body)) {
      return body;
    }
    return checkRecord<Principal>('OperatorView', body);
  }
  const answer = await answered(first);
  if (code === undefined && answer.code === 'MFA_REQUIRED') {
    return { mfaRequired: true };
  }
  if (answer.code === 'CSRF_REQUIRED' || (answer.code === null && first.status === 403)) {
    const retry = await post('/api/v1/login', payload);
    if (isFailure(retry)) {
      return retry;
    }
    if (retry.ok) {
      const body = await jsonOrFail(retry);
      if (isFailure(body)) {
        return body;
      }
      return checkRecord<Principal>('OperatorView', body);
    }
    const retried = await answered(retry);
    return code === undefined && retried.code === 'MFA_REQUIRED'
      ? { mfaRequired: true }
      : classify(retry, retried);
  }
  return classify(first, answer);
}

export async function rotatePassword(current: string, next: string): Promise<Principal | Failure> {
  const response = await post(
    '/api/v1/session/password',
    requestBody('PasswordChange', { current, newPassword: next }),
  );
  if (isFailure(response)) {
    return response;
  }
  if (response.status === 204) {
    return await readSession();
  }
  return classify(response, await answered(response));
}

/**
 * The contract answers logout with 204 and no body, so anything the fetch answered that is not a 4xx or a
 * 5xx counts as done. A refused logout is not: the session is still live, and flipping to the signed-out screen
 * would be the interface telling the operator something happened that did not. The old 302 needed no special
 * handling either - the change is that a same-origin SPA no longer has a server-rendered page to redirect to.
 */
export async function signOut(): Promise<Failure | null> {
  const response = await post('/api/v1/logout', {});
  if (isFailure(response)) {
    return response;
  }
  return response.status >= 400 ? classify(response, await answered(response)) : null;
}
