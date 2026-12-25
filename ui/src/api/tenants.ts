// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * Tenants, members and accounts: the sixth screen.
 *
 * <p>Every route below was already delivered by the control plane; this is the first reader of fifteen of them.
 * The writes answer 204 with an empty body, so {@link noContent} is the only place that decides a write
 * succeeded - calling response.json() on a 204 throws, and a refusal must still travel through
 * {@link classify} so the operator sees the machine code rather than a browser console message.
 */

import { checkRecord, requestBody } from './contract';
import type { ApiCallPath } from './routes';
import {
  DEFAULT_PAGE_SIZE,
  answered,
  call,
  classify,
  isFailure,
  jsonOrFail,
  pageUrl,
  noContent,
  post,
  write,
  type Failure,
  type Page,
} from './core';
import type { Principal } from './session';

export const TENANT_ROLES = ['OWNER', 'OPERATOR', 'OBSERVER'] as const;

/**
 * The one password rule the control plane enforces (`AccountPolicy.MIN_PASSWORD_LENGTH`): length, no
 * composition. The console checks the same number so a typed password is refused in the form rather than by
 * the server after submit; inventing stricter rules here would refuse passwords the server accepts.
 */
export const MIN_PASSWORD_LENGTH = 12;

export interface RoleView {
  id: string;
  slug: string;
  nameKey: string;
  builtin: boolean;
  version: number;
  actions: string[];
  menus: string[];
  scopes: Record<string, { kind: string; ids: string[] }>;
}

/**
 * The write shape of a role. `scopes` is not a convenience field: the control plane refuses a write that
 * omits it, so the editor carries the existing scopes through an update and clones them from a template on
 * create. An id in a CUSTOM scope is a tenant row, checked by the server.
 */
export interface RoleScopeBody {
  resourceType: string;
  kind: string;
  ids: string[];
}

export interface RoleWriteBody {
  nameKey: string;
  actions: string[];
  menus: string[];
  scopes: RoleScopeBody[];
}

export interface CreateRoleBody extends RoleWriteBody {
  slug: string;
}

export interface UpdateRoleBody extends RoleWriteBody {
  expectedVersion: number;
}

export interface MemberRolesView {
  roleIds: string[];
}

/** The caller's own memberships, not a fleet-wide tenant directory: an id the caller is not in never appears. */
export interface TenantOption {
  tenant: string;
  /** null is a real answer: the bootstrapped tenant was never given a name in the registry. */
  displayName: string | null;
  roles: string[];
  current: boolean;
  status: 'ACTIVE' | 'SUSPENDED';
}

export interface TenantView {
  tenant: string;
  roles: string[];
  current: boolean;
}

/** One person in this tenant. `status` and `passwordChangeRequired` are global account facts, not roles. */
export interface Member {
  id: string;
  loginName: string;
  displayName: string;
  roles: string[];
  status: string;
  passwordChangeRequired: boolean;
  mfaEnrolled: boolean;
}

/** Rebuilt from this tenant's own audit chain, so `complete=false` means the walk stopped at its cap. */
export interface FormerMember {
  id: string;
  loginName: string;
  displayName: string;
  removedAtSeq: number;
  removedAtEpochMillis: number;
}

export interface FormerMembers {
  members: FormerMember[];
  complete: boolean;
  eventsRead: number;
}

export interface CreatedUser {
  id: string;
  loginName: string;
  displayName: string;
  roles: string[];
}

export async function listOwnTenants(
  current = 1,
  size = DEFAULT_PAGE_SIZE,
  query = '',
): Promise<Page<TenantOption> | Failure> {
  const base: string = pageUrl('/api/v1/tenants', current, size);
  // The query rides the same URL shape; `pageUrl` omits the query entirely for the default first page,
  // so the separator depends on what it actually returned rather than on the arguments.
  const url = (
    query ? `${base}${base.includes('?') ? '&' : '?'}q=${encodeURIComponent(query)}` : base
  ) as ApiCallPath;
  const response = await call(url);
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
  const page = body as Page<TenantOption>;
  return {
    ...page,
    records: page.records.map((item) => checkRecord<TenantOption>('TenantOption', item)),
  };
}

/** Self-service tenant creation state: the switch, the ceiling and whether either currently blocks the
 *  "create" door. Disabled up front rather than refused after a name was typed. */
export interface TenantSelfServeView {
  enabled: boolean;
  maxCount: number;
  tenantCount: number;
  blocked: boolean;
}

export async function readTenantSelfServe(): Promise<TenantSelfServeView | Failure> {
  const response = await call('/api/v1/tenants/self-serve');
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
  return checkRecord<TenantSelfServeView>('TenantSelfServeView', body);
}

/** The directory behind cross-tenant cooperation. Only a platform administrator can read it - the whole
 *  point of the endpoint is that a normal member must not enumerate tenants they do not belong to. */
export interface PlatformTenantView {
  tenantId: string;
  displayName: string;
  status: string;
}

export async function listPlatformTenants(): Promise<PlatformTenantView[] | Failure> {
  const response = await call('/api/v1/platform/tenants');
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
  const list = body as PlatformTenantView[];
  return list.map((item) => checkRecord<PlatformTenantView>('PlatformTenantView', item));
}

/**
 * Moves the session, not just the screen: the control plane changes the session id and rewrites the security
 * context, and the caller holds a different set of roles there. The caller must re-read `/api/v1/session`
 * afterwards - a stale Principal would let the console offer buttons the new tenant refuses.
 */
export async function selectTenant(tenant: string): Promise<TenantView | Failure> {
  const response = await post('/api/v1/tenants/select', requestBody('SelectRequest', { tenant }));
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
  return checkRecord<TenantView>('TenantView', body);
}

/** Founding a tenant does not move the session: the operator stays where they were and gains a second place. */
export async function createTenant(displayName: string): Promise<TenantView | Failure> {
  const response = await post(
    '/api/v1/tenants',
    requestBody('CreateTenantRequest', { displayName }),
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
  return checkRecord<TenantView>('TenantView', body);
}

export async function listMembers(
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<Member> | Failure> {
  const response = await call(pageUrl('/api/v1/tenants/members', current, size));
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
  const page = body as Page<Member>;
  return {
    ...page,
    records: page.records.map((item) => checkRecord<Member>('MemberView', item)),
  };
}

export async function listFormerMembers(): Promise<FormerMembers | Failure> {
  const response = await call('/api/v1/tenants/members/former');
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
  return body as FormerMembers;
}

/**
 * Exactly one of the two identifiers names the account. The id comes from the roster or the
 * former-members read; the login name is the route's answer for an existing account this tenant has
 * never seen, whose id no read here would show.
 */
export type MembershipGrant =
  { userId: string; loginName?: never } | { loginName: string; userId?: never };

export async function grantMembership(
  target: MembershipGrant,
  roles: string[],
): Promise<true | Failure> {
  return noContent(
    await post('/api/v1/tenants/members', requestBody('AddMemberRequest', { ...target, roles })),
  );
}

export async function revokeMembership(userId: string, roles: string[]): Promise<true | Failure> {
  return noContent(
    await post('/api/v1/tenants/members/revoke', requestBody('MemberRequest', { userId, roles })),
  );
}

export async function listRoles(): Promise<RoleView[] | Failure> {
  const response = await call('/api/v1/roles');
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
  return (body as unknown[]).map((role) => checkRecord<RoleView>('RoleDefinitionView', role));
}

export async function createRole(body: CreateRoleBody): Promise<RoleView | Failure> {
  const response = await post('/api/v1/roles', requestBody('CreateRoleBody', body));
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const parsed = await jsonOrFail(response);
  if (isFailure(parsed)) {
    return parsed;
  }
  return checkRecord<RoleView>('RoleDefinitionView', parsed);
}

/** `expectedVersion` is the row the editor opened; a second writer gets CONFLICT rather than overlaying it. */
export async function updateRole(
  roleId: string,
  body: UpdateRoleBody,
): Promise<RoleView | Failure> {
  const response = await write(
    'PUT',
    `/api/v1/roles/${roleId}`,
    requestBody('UpdateRoleBody', body),
  );
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const parsed = await jsonOrFail(response);
  if (isFailure(parsed)) {
    return parsed;
  }
  return checkRecord<RoleView>('RoleDefinitionView', parsed);
}

export async function deleteRole(roleId: string): Promise<true | Failure> {
  return noContent(await write('DELETE', `/api/v1/roles/${roleId}`));
}

export async function readMemberRoles(userId: string): Promise<MemberRolesView | Failure> {
  const response = await call(`/api/v1/members/${userId}/roles`);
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
  return checkRecord<MemberRolesView>('MemberRolesView', body);
}

export async function assignMemberRoles(
  userId: string,
  roleIds: string[],
): Promise<true | Failure> {
  const response = await write(
    'PUT',
    `/api/v1/members/${userId}/roles`,
    requestBody('AssignRolesBody', { roles: roleIds }),
  );
  if (isFailure(response)) {
    return response;
  }
  return noContent(response);
}

/** One invitation still waiting in this tenant. The secret is never in here; the id is what revoke takes. */
export interface Invitation {
  id: string;
  loginName: string;
  displayName: string;
  roles: string[];
  createdBy: string;
  createdAtEpochMillis: number;
  expiresAtEpochMillis: number;
  expired: boolean;
}

/** The one answer that carries the secret. Nothing else in this module returns it. */
export interface CreatedInvitation {
  id: string;
  code: string;
  expiresAtEpochMillis: number;
}

export async function listInvitations(
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<Invitation> | Failure> {
  const response = await call(pageUrl('/api/v1/invitations', current, size));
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
  const page = body as Page<Invitation>;
  return {
    ...page,
    records: page.records.map((item) => checkRecord<Invitation>('InvitationView', item)),
  };
}

export async function createInvitation(request: {
  loginName: string;
  displayName?: string;
  roles: string[];
  ttlHours?: number;
}): Promise<CreatedInvitation | Failure> {
  const response = await post(
    '/api/v1/invitations',
    requestBody('CreateInvitationRequest', request),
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
  return checkRecord<CreatedInvitation>('InvitationCreated', body);
}

export async function revokeInvitation(invitationId: string): Promise<true | Failure> {
  return noContent(
    await write('DELETE', `/api/v1/invitations/${encodeURIComponent(invitationId)}`),
  );
}

/**
 * Accepting is the one call here made before anybody is signed in: it proves the invitation, creates the
 * account and opens the session, so the answer is the same Principal every other sign-in answers with.
 */
export async function acceptInvitation(
  code: string,
  password: string,
): Promise<Principal | Failure> {
  const response = await post(
    '/api/v1/invitations/accept',
    requestBody('AcceptRequest', { code, password }),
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
  return checkRecord<Principal>('OperatorView', body);
}

export async function createUser(request: {
  loginName: string;
  displayName: string;
  password: string;
  roles: string[];
}): Promise<CreatedUser | Failure> {
  const response = await post('/api/v1/users', requestBody('NewUser', request));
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
  return body as CreatedUser;
}

/** The new secret is never echoed back; the platform only sets the "must rotate" flag on the account. */
export async function resetMemberPassword(
  userId: string,
  password: string,
): Promise<true | Failure> {
  return noContent(
    await post('/api/v1/users/password/reset', requestBody('PasswordReset', { userId, password })),
  );
}

/**
 * The repair half of the binding door, OWNER only: removes the account's binding under one issuer
 * and ends every session it holds in every tenant - a wrong binding was also a working way in. The local
 * password stays. The issuer travels in the body because it is a URL; an account with no binding under it
 * answers 400, and so does an id that is not this tenant's to touch.
 */
export async function unbindMemberOidc(userId: string, issuer: string): Promise<true | Failure> {
  return noContent(
    await post('/api/v1/users/oidc/unbind', requestBody('OidcBinding', { userId, issuer })),
  );
}

/** Two routes rather than one with a status in the body: stopping and reinstating are different judgements. */
export async function setAccountStatus(userId: string, enabled: boolean): Promise<true | Failure> {
  return noContent(
    await post(
      enabled ? '/api/v1/users/enable' : '/api/v1/users/disable',
      requestBody('AccountReference', { userId }),
    ),
  );
}

/**
 * A session the registry currently holds for this tenant. `id` is the public handle the eviction route takes -
 * never the token or its digest, which is also why the list is allowed to show it.
 */
export interface OperatorSession {
  id: string;
  userId: string;
  loginName: string;
  displayName: string;
  createdAtEpochMillis: number;
  lastSeenAtEpochMillis: number;
}

export async function listSessions(
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<OperatorSession> | Failure> {
  const response = await call(pageUrl('/api/v1/sessions', current, size));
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
  const page = body as Page<OperatorSession>;
  return {
    ...page,
    records: page.records.map((item) => checkRecord<OperatorSession>('SessionView', item)),
  };
}

/**
 * Ends one session by the public id the list shows. 204 and nothing back; the next request carrying that
 * session is refused by the session filter. Ending the caller's own session is allowed, and this console
 * therefore returns to the sign-in screen on its next request rather than promising the current one is cut.
 */
export async function evictSession(sessionId: string): Promise<true | Failure> {
  return noContent(await write('DELETE', `/api/v1/sessions/${sessionId}`));
}

/**
 * The OWNER-only rescue after a lost authenticator. Nothing is echoed back: the next thing the person sees is a
 * sign-in that asks them to enroll again.
 */
export async function resetMemberMfa(userId: string): Promise<true | Failure> {
  return noContent(
    await post('/api/v1/users/mfa/reset', requestBody('AccountReference', { userId })),
  );
}
