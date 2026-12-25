// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { DEFAULT_PAGE_SIZE, call, post, write, type Failure, type Page } from '../core';
import type { ApiCallPath } from '../routes';
import { readOrFail } from './codec';

export type PipelineQueueItemState = 'WAITING' | 'CLAIMED' | 'ADMITTED' | 'EXPIRED' | 'CANCELLED';
export type PipelineQueueSubjectType = 'RUN' | 'STAGE';
export type PipelineConcurrencyScope = 'TENANT' | 'DEFINITION' | 'GLOBAL';

export interface PipelineQueueItemView {
  id: string;
  tenantId: string;
  /** The registry's name for `tenantId`; null when no row answers, so the id stays readable. */
  tenantName?: string | null;
  subjectType: PipelineQueueSubjectType;
  subjectId: string;
  runId: string;
  stageRunId: string | null;
  concurrencyKey: string;
  priority: number;
  state: PipelineQueueItemState;
  queuedAtEpochMillis: number;
  expiresAtEpochMillis: number;
  waitMillis: number;
}

export interface PipelineConcurrencyPolicyView {
  tenantId: string;
  scope: PipelineConcurrencyScope;
  scopeKey: string;
  maxActiveRuns: number;
  maxActiveStages: number;
  weight: number;
  version: number;
  updatedBy: string;
  updatedAtEpochMillis: number;
}

export interface PipelineConcurrencyPolicyWrite {
  scope: PipelineConcurrencyScope;
  scopeKey: string;
  tenantId?: string | null;
  maxActiveRuns: number;
  maxActiveStages: number;
  weight: number;
  expectedVersion: number;
}

export async function listPipelineQueue(
  tenantId?: string,
  state?: PipelineQueueItemState,
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<PipelineQueueItemView> | Failure> {
  const query = new URLSearchParams({ current: String(current), size: String(size) });
  if (tenantId) query.set('tenantId', tenantId);
  if (state) query.set('state', state);
  const response = await call(`/api/v1/pipeline-admin/queue?${query}` as ApiCallPath);
  return readOrFail<Page<PipelineQueueItemView> | Failure>(response);
}

export async function admitPipelineQueueItem(
  id: string,
  reason: string,
): Promise<PipelineQueueItemView | Failure> {
  const response = await post(`/api/v1/pipeline-admin/queue/${id}/admit` as ApiCallPath, {
    reason,
  });
  return readOrFail<PipelineQueueItemView | Failure>(response);
}

export async function expirePipelineQueueItem(
  id: string,
  reason: string,
): Promise<PipelineQueueItemView | Failure> {
  const response = await post(`/api/v1/pipeline-admin/queue/${id}/expire` as ApiCallPath, {
    reason,
  });
  return readOrFail<PipelineQueueItemView | Failure>(response);
}

export async function listPipelineConcurrencyPolicies(
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<PipelineConcurrencyPolicyView> | Failure> {
  const query = new URLSearchParams({ current: String(current), size: String(size) });
  const response = await call(`/api/v1/pipeline-admin/limits?${query}` as ApiCallPath);
  return readOrFail<Page<PipelineConcurrencyPolicyView> | Failure>(response);
}

export async function updatePipelineConcurrencyPolicy(
  body: PipelineConcurrencyPolicyWrite,
): Promise<PipelineConcurrencyPolicyView | Failure> {
  const response = await write('PUT', '/api/v1/pipeline-admin/limits' as ApiCallPath, body);
  return readOrFail<PipelineConcurrencyPolicyView | Failure>(response);
}
