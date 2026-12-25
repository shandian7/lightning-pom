// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { requestBody } from '../contract';
import { call, post, type Failure } from '../core';
import type { ApiCallPath } from '../routes';
import { readOrFail, runPath } from './codec';
import type { PipelineApprovalView } from './runs';
import type {
  PipelineNotificationStatus,
  PipelineQueueState,
  PipelineStageRowRole,
  PipelineStageStatus,
} from './types';

export interface PipelineStageView {
  stageRunId: string;
  stageKey: string;
  attempt: number;
  targetKey: string;
  status: PipelineStageStatus;
  configVersion: number;
  configJson: string;
  resolvedConfigJson: string;
  targetKind: 'AGENT' | 'RUNNER' | 'CHANNEL' | null;
  targetId: string | null;
  upstreamStageRunId: string | null;
  buildRunId: string | null;
  releaseBatchId: string | null;
  releaseBatchIds: string[];
  scriptRunId: string | null;
  commandRunId: string | null;
  notificationDeliveryId: string | null;
  runnerId: string | null;
  reason: string | null;
  errorCode: string | null;
  errorMessage: string | null;
  cancelRequestedAtEpochMillis: number | null;
  cancelAckResult: string | null;
  cancelAckAtEpochMillis: number | null;
  startedAtEpochMillis: number | null;
  endedAtEpochMillis: number | null;
  notificationStatus: PipelineNotificationStatus | null;
  notificationAttempts: number | null;
  notificationLastError: string | null;
  approval: PipelineApprovalView | null;
  attemptStageRunId: string | null;
  rowRole: PipelineStageRowRole;
  instanceKey: string;
  instanceIndex: number;
  matrixValuesJson: string;
  aggregateStageRunId: string | null;
  parentStageRunId: string | null;
  maxAttempts: number;
  currentAttempt: number;
  nextRetryAtEpochMillis: number | null;
  lastFailureCode: string | null;
  conditionResult: string | null;
  joinResult: string | null;
  outputs: Record<string, unknown>;
  concurrencyKey: string | null;
  queueState: PipelineQueueState | null;
  priority: number;
  queuedAtEpochMillis: number | null;
  queueExpiresAtEpochMillis: number | null;
  claimToken: string | null;
  claimExpiresAtEpochMillis: number | null;
}

export interface PipelineStageRetryAccepted {
  runId: string;
  stageRunId: string;
  attempt: number;
}

export interface PipelineLogEntry {
  seq: number;
  stream: string;
  text: string;
}

export interface PipelineLogView {
  entries: PipelineLogEntry[];
  nextSeq: number;
  done: boolean;
  truncated: boolean;
}

export async function listPipelineStages(
  id: string,
  stageKey?: string,
  includeAttempts = true,
): Promise<PipelineStageView[] | Failure> {
  const query = new URLSearchParams();
  if (stageKey) query.set('stageKey', stageKey);
  if (!includeAttempts) query.set('includeAttempts', 'false');
  const suffix = query.size > 0 ? `?${query}` : '';
  const response = await call(`${runPath(id)}/stages${suffix}`);
  return readOrFail<PipelineStageView[] | Failure>(response);
}

export async function getPipelineLogs(
  id: string,
  stageRunId: string,
  afterSeq = 1,
  limit = 200,
  attempt?: number,
): Promise<PipelineLogView | Failure> {
  const query = new URLSearchParams({ afterSeq: String(afterSeq), limit: String(limit) });
  if (attempt !== undefined) query.set('attempt', String(attempt));
  const response = await call(`${runPath(id)}/stages/${stageRunId}/logs?${query}`);
  return readOrFail<PipelineLogView | Failure>(response);
}

export async function approvePipelineStage(
  runId: string,
  stageRunId: string,
  comment?: string,
): Promise<PipelineApprovalView | Failure> {
  const response = await post(`${runPath(runId)}/stages/${stageRunId}/approve` as ApiCallPath, {
    comment,
  });
  return readOrFail<PipelineApprovalView | Failure>(response);
}

export async function rejectPipelineStage(
  runId: string,
  stageRunId: string,
  comment?: string,
): Promise<PipelineApprovalView | Failure> {
  const response = await post(`${runPath(runId)}/stages/${stageRunId}/reject` as ApiCallPath, {
    comment,
  });
  return readOrFail<PipelineApprovalView | Failure>(response);
}

export async function approvePipelineApproval(
  runId: string,
  approvalId: string,
  comment?: string,
): Promise<PipelineApprovalView | Failure> {
  const response = await post(`${runPath(runId)}/approvals/${approvalId}/approve` as ApiCallPath, {
    comment,
  });
  return readOrFail<PipelineApprovalView | Failure>(response);
}

export async function rejectPipelineApproval(
  runId: string,
  approvalId: string,
  comment?: string,
): Promise<PipelineApprovalView | Failure> {
  const response = await post(`${runPath(runId)}/approvals/${approvalId}/reject` as ApiCallPath, {
    comment,
  });
  return readOrFail<PipelineApprovalView | Failure>(response);
}

export async function retryPipelineStage(
  runId: string,
  stageRunId: string,
  instanceKey?: string,
  targetKey?: string,
): Promise<PipelineStageRetryAccepted | Failure> {
  const response = await post(
    `${runPath(runId)}/stages/${stageRunId}/retry` as ApiCallPath,
    requestBody('RetryStage', { instanceKey, targetKey, idempotencyKey: crypto.randomUUID() }),
  );
  return readOrFail<PipelineStageRetryAccepted | Failure>(response);
}
