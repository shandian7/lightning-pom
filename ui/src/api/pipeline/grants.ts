// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { DEFAULT_PAGE_SIZE, call, post, write, type Failure, type Page } from '../core';
import type { ApiCallPath } from '../routes';
import { readOrFail } from './codec';

export type PipelineGrantDirection = 'INBOUND' | 'OUTBOUND';
export type PipelineGrantScope =
  'TRIGGER' | 'CALL' | 'READ_STATUS' | 'READ_OUTPUT' | 'READ_ARTIFACT' | 'READ_LOG';

export interface PipelineGrantView {
  id: string;
  tenantId: string;
  direction: PipelineGrantDirection;
  counterpartyTenantId: string;
  /** The counterparty's registry name, read for this existing grant; null when no row answers. */
  counterpartyTenantName?: string | null;
  upstreamDefinitionId: string;
  upstreamDefinitionName?: string | null;
  downstreamDefinitionId: string;
  downstreamDefinitionName?: string | null;
  scopes: PipelineGrantScope[];
  enabled: boolean;
  approved: boolean;
  expiresAtEpochMillis: number | null;
  createdAtEpochMillis: number;
  updatedAtEpochMillis: number;
}

export interface PipelineGrantWrite {
  direction: PipelineGrantDirection;
  counterpartyTenantId: string;
  upstreamDefinitionId: string;
  downstreamDefinitionId: string;
  scopes: PipelineGrantScope[];
  enabled?: boolean;
  expiresAtEpochMillis?: number | null;
}

export async function listPipelineGrants(
  direction?: PipelineGrantDirection | null,
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<PipelineGrantView> | Failure> {
  const query = new URLSearchParams({ current: String(current), size: String(size) });
  if (direction) query.set('direction', direction);
  const response = await call(`/api/v1/pipeline-grants?${query}` as ApiCallPath);
  return readOrFail<Page<PipelineGrantView> | Failure>(response);
}

export async function createPipelineGrant(
  body: PipelineGrantWrite,
): Promise<PipelineGrantView | Failure> {
  const response = await write('POST', '/api/v1/pipeline-grants' as ApiCallPath, body);
  return readOrFail<PipelineGrantView | Failure>(response);
}

export async function approvePipelineGrant(grantId: string): Promise<PipelineGrantView | Failure> {
  const response = await post(`/api/v1/pipeline-grants/${grantId}/approve` as ApiCallPath, {});
  return readOrFail<PipelineGrantView | Failure>(response);
}

export async function revokePipelineGrant(grantId: string): Promise<PipelineGrantView | Failure> {
  const response = await post(`/api/v1/pipeline-grants/${grantId}/revoke` as ApiCallPath, {});
  return readOrFail<PipelineGrantView | Failure>(response);
}
