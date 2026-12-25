// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * Cross-tenant invite codes (Phase 5).
 *
 * <p>The counterparty's tenant id and definition ids never leave this surface as something an operator has to
 * type: one side picks its own resource and mints an opaque code, the other pastes that code, previews what it
 * is about to accept and confirms. The plaintext code exists exactly once, in the create answer.
 *
 * <p>There is deliberately no "look up any tenant / definition" route here - a preview is reachable only by
 * presenting a code, so the invite table cannot be used to enumerate tenants.
 */

import {
  answered,
  call,
  classify,
  isFailure,
  jsonOrFail,
  pageUrl,
  post,
  type Failure,
  type Page,
} from './core';
import { checkRecord } from './contract';
import type { ApiCallPath } from './routes';

export type CrossTenantInviteType = 'GRANT' | 'TEMPLATE_SHARE';
/** Which side of the pair the issuer offers; absent for a template share, which is one-directional. */
export type CrossTenantOfferedSide = 'UPSTREAM' | 'DOWNSTREAM';

export interface CreateCrossTenantInvite {
  inviteType: CrossTenantInviteType;
  /** The issuer's own resource: the pipeline definition it offers, or the template it shares. */
  resourceId: string;
  offeredSide?: CrossTenantOfferedSide;
  maxUses?: number;
  expiresAtEpochMillis?: number;
}

export interface InviteCreatedView {
  id: string;
  /** Shown once. The server keeps only its hash, so a lost code means minting another. */
  token: string;
  expiresAtEpochMillis: number;
}

export interface InvitePreviewView {
  inviteType: CrossTenantInviteType;
  issuerTenantName: string;
  remoteResourceName: string;
  remoteSide: CrossTenantOfferedSide | null;
  expiresAtEpochMillis: number;
}

export interface RedeemCrossTenantInvite {
  token: string;
  /** Required for a grant: the receiving tenant's own definition on the opposite side. */
  localDefinitionId?: string;
}

export interface RedeemedInviteView {
  kind: CrossTenantInviteType;
  grantId: string | null;
  shareId: string | null;
  counterpartyTenantId: string;
  counterpartyTenantName: string;
}

/** The four invite routes land with the Phase 5 controllers; until then they are cast here. */
function path(suffix: string): ApiCallPath {
  return `/api/v1/cross-tenant-invites${suffix}` as ApiCallPath;
}

/** Mint a code. The plaintext rides in this answer and nowhere else. */
export async function createCrossTenantInvite(
  body: CreateCrossTenantInvite,
): Promise<InviteCreatedView | Failure> {
  const answer = await post(path(''), body);
  if (isFailure(answer)) {
    return answer;
  }
  if (!answer.ok) {
    return classify(answer, await answered(answer));
  }
  return (await jsonOrFail(answer)) as InviteCreatedView;
}

/** What accepting this code would mean, without revealing the other side's ids. */
export async function previewCrossTenantInvite(
  token: string,
): Promise<InvitePreviewView | Failure> {
  const answer = await post(path('/preview'), { token });
  if (isFailure(answer)) {
    return answer;
  }
  if (!answer.ok) {
    return classify(answer, await answered(answer));
  }
  return (await jsonOrFail(answer)) as InvitePreviewView;
}

/** Consume the code and create the grant / share it stands for. */
export async function redeemCrossTenantInvite(
  body: RedeemCrossTenantInvite,
): Promise<RedeemedInviteView | Failure> {
  const answer = await post(path('/redeem'), body);
  if (isFailure(answer)) {
    return answer;
  }
  if (!answer.ok) {
    return classify(answer, await answered(answer));
  }
  return (await jsonOrFail(answer)) as RedeemedInviteView;
}

/**
 * One row of the issuer's roster. The plaintext is absent by construction - it was shown once and never
 * stored - so the row can only say what is still waiting, not reopen a lost code.
 */
export interface IssuedInviteView {
  id: string;
  inviteType: CrossTenantInviteType;
  offeredSide: CrossTenantOfferedSide | null;
  state: 'PENDING' | 'REDEEMED' | 'EXPIRED' | 'REVOKED';
  maxUses: number;
  usedCount: number;
  expiresAtEpochMillis: number;
  createdAtEpochMillis: number;
}

/** This tenant's own codes, newest first; the counterparty's side of the story lives on their roster. */
export async function listMyCrossTenantInvites(
  current = 1,
  size = 20,
): Promise<Page<IssuedInviteView> | Failure> {
  const response = await call(pageUrl('/api/v1/cross-tenant-invites/mine', current, size));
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
  const body = parsed as Page<IssuedInviteView>;
  return {
    ...body,
    records: body.records.map((item) => checkRecord<IssuedInviteView>('IssuedInviteView', item)),
  };
}

/** Withdraw an unused code. Idempotent: revoking twice is not an error. */
export async function revokeCrossTenantInvite(id: string): Promise<true | Failure> {
  const response = await call(`/api/v1/cross-tenant-invites/${id}/revoke` as ApiCallPath, {
    method: 'POST',
  });
  if (isFailure(response)) {
    return response;
  }
  if (response.status === 204 || response.ok) {
    return true;
  }
  return classify(response, await answered(response));
}
