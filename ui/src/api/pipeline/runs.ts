// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { requestBody } from '../contract';
import { call, post, type Failure } from '../core';
import { definitionPath, readOrFail, runPath } from './codec';
import type {
  PipelineApprovalPolicy,
  PipelineCancelOutcome,
  PipelineDefinitionOptions,
  PipelineDependency,
  PipelineFailurePolicy,
  PipelineJoin,
  PipelineMatrix,
  PipelineOutput,
  PipelineRepeat,
  PipelineRetry,
  PipelineStageConfig,
  PipelineSubPipeline,
  PipelineExecutionMode,
  PipelineQueueState,
  PipelineRunAccepted,
  PipelineRunIf,
  PipelineRunStatus,
  PipelineStageKind,
  PipelineStageStatus,
  PipelineTriggerSource,
} from './types';

export interface PipelineRunSummaryView {
  id: string | null;
  runNo: number;
  status: PipelineRunStatus;
  triggerSource: PipelineTriggerSource;
  startedAtEpochMillis: number | null;
  endedAtEpochMillis: number | null;
}

export interface PipelineRunHistoryView {
  records: PipelineRunSummaryView[];
  nextBeforeRunNo: number;
}

export interface PipelineDefinitionSnapshot {
  name: string;
  description: string;
  enabled: boolean;
  definitionVersion: number;
  executionMode?: PipelineExecutionMode;
  deliveryFailureAffectsRun: boolean;
  stages: Array<{
    stageKey: string;
    kind: PipelineStageKind;
    positionIndex: number;
    configVersion: number;
    config: PipelineStageConfig;
    failurePolicy: PipelineFailurePolicy;
    runIf: PipelineRunIf;
    timeoutSeconds: number;
    enabled: boolean;
    parallelGroup: string | null;
    dependsOn?: PipelineDependency[];
    orchestration?: {
      when?: string | null;
      join?: PipelineJoin | null;
      retry?: PipelineRetry | null;
      matrix?: PipelineMatrix | null;
      repeat?: PipelineRepeat | null;
      pipeline?: PipelineSubPipeline | null;
      outputs?: PipelineOutput[];
      concurrencyKey?: string | null;
      approval?: PipelineApprovalPolicy | null;
    } | null;
  }>;
  options?: PipelineDefinitionOptions;
}

export interface PipelineRevisionView {
  definitionId: string;
  version: number;
  definitionSnapshot: PipelineDefinitionSnapshot;
  changeSummary: string | null;
  createdBy: string;
  createdAtEpochMillis: number;
}

export interface PipelineSimulationView {
  simulationId: string;
  definitionId: string;
  topologicalOrder: string[];
  readyWaves: string[][];
  criticalPath: string[];
  conditionResults: Record<string, string>;
  joinResults: Record<string, string>;
  expectedConcurrencyPeak: number;
  matrixInstances: number;
  loopInstances: number;
  warnings: string[];
  errors: string[];
  dryRun: boolean;
  createdAtEpochMillis: number;
  expiresAtEpochMillis: number;
}

export interface PipelineSimulationRequest {
  parameters?: Record<string, unknown>;
  statuses?: Record<string, PipelineStageStatus>;
  outputs?: Record<string, Record<string, unknown>>;
  dryRun?: boolean;
}

export interface CrossTenantRunView {
  id: string;
  definitionId: string;
  status: PipelineRunStatus;
  errorCode: string | null;
  errorMessage: string | null;
  startedAtEpochMillis: number | null;
  endedAtEpochMillis: number | null;
  outputsAllowed: boolean;
  outputs: Record<string, unknown>;
}

export function isCrossTenantRunView(
  run: PipelineRunView | CrossTenantRunView,
): run is CrossTenantRunView {
  return !('definitionSnapshot' in run);
}

export interface PipelineRunView {
  id: string;
  definitionId: string;
  definitionVersion: number;
  runNo: number;
  status: PipelineRunStatus;
  triggerSource: PipelineTriggerSource;
  triggeredBy: string;
  rerunOf: string | null;
  cancelRequestedAtEpochMillis: number | null;
  startedAtEpochMillis: number | null;
  endedAtEpochMillis: number | null;
  errorCode: string | null;
  errorMessage: string | null;
  definitionSnapshot: PipelineDefinitionSnapshot;
  formatVersion: number;
  definitionRevision: number | null;
  executionMode: PipelineExecutionMode;
  activeSlot: number | null;
  concurrencyKey: string | null;
  queueState: PipelineQueueState | null;
  queuedAtEpochMillis: number | null;
  queueExpiresAtEpochMillis: number | null;
  parentRunId: string | null;
  rootRunId: string | null;
  parentStageRunId: string | null;
  callDepth: number;
  chainDepth: number;
  parameters: Record<string, unknown>;
  outputs: Record<string, unknown>;
}

export interface PipelineGraphView {
  nodes: PipelineGraphNode[];
  edges: PipelineGraphEdge[];
}

export interface PipelineGraphNode {
  id: string;
  parentId: string | null;
  stageKey: string;
  kind: PipelineStageKind;
  positionIndex: number;
  status: PipelineStageStatus;
  reason: string | null;
  errorCode: string | null;
  currentAttempt: number;
  maxAttempts: number;
  instanceKey: string;
  instanceIndex: number;
  targetKey: string;
  matrixValuesJson: string;
  startedAtEpochMillis: number | null;
  endedAtEpochMillis: number | null;
  durationMillis: number | null;
  conditionResult: string | null;
  joinResult: string | null;
  queueState: PipelineQueueState | null;
  concurrencyKey: string | null;
  subRunId: string | null;
  subRunTenantId: string | null;
  subRunDefinitionId: string | null;
  blockingReason: string | null;
  outputs: Record<string, unknown>;
}

export interface PipelineGraphEdge {
  id: string;
  from: string;
  to: string;
  fromStageKey: string;
  toStageKey: string;
  when: string;
  state: string;
}

export interface PipelineApprovalVoteView {
  approverId: string;
  decision: 'APPROVE' | 'REJECT';
  comment: string | null;
  decidedAtEpochMillis: number;
}

export interface PipelineApprovalView {
  id: string;
  stageRunId: string;
  status: 'PENDING' | 'APPROVED' | 'REJECTED' | 'TIMED_OUT';
  requestedAtEpochMillis: number;
  deadlineAtEpochMillis: number;
  approverIds: string[];
  decidedAtEpochMillis: number | null;
  decidedBy: string | null;
  comment: string | null;
  votes: PipelineApprovalVoteView[];
}

export interface PipelineCancelView {
  outcome: PipelineCancelOutcome;
  runId: string;
  status: PipelineRunStatus;
  cancelRequestedAtEpochMillis: number | null;
}

export async function listPipelineRuns(
  id: string,
  beforeRunNo?: number,
  limit = 20,
): Promise<PipelineRunHistoryView | Failure> {
  const query = new URLSearchParams({ limit: String(limit) });
  if (beforeRunNo !== undefined) query.set('beforeRunNo', String(beforeRunNo));
  const response = await call(`${definitionPath(id)}/runs?${query}`);
  return readOrFail<PipelineRunHistoryView | Failure>(response);
}

export async function getPipelineRun(
  id: string,
): Promise<PipelineRunView | CrossTenantRunView | Failure> {
  const response = await call(runPath(id));
  return readOrFail<PipelineRunView | CrossTenantRunView | Failure>(response);
}

export async function getPipelineGraph(id: string): Promise<PipelineGraphView | Failure> {
  const response = await call(`${runPath(id)}/graph`);
  return readOrFail<PipelineGraphView | Failure>(response);
}

export async function cancelPipelineRun(id: string): Promise<PipelineCancelView | Failure> {
  const response = await post(`${runPath(id)}/cancel`, {});
  return readOrFail<PipelineCancelView | Failure>(response);
}

export async function rerunPipeline(
  id: string,
  useCurrentDefinition = false,
  idempotencyKey?: string,
): Promise<PipelineRunAccepted | Failure> {
  const response = await post(
    `${runPath(id)}/rerun`,
    requestBody('RerunPipeline', { useCurrentDefinition, idempotencyKey }),
  );
  return readOrFail<PipelineRunAccepted | Failure>(response);
}

export async function pausePipelineRun(
  id: string,
  reason?: string,
): Promise<PipelineRunView | Failure> {
  const response = await post(`${runPath(id)}/pause`, requestBody('PausePipeline', { reason }));
  return readOrFail<PipelineRunView | Failure>(response);
}

export async function resumePipelineRun(id: string): Promise<PipelineRunView | Failure> {
  const response = await post(`${runPath(id)}/resume`, {});
  return readOrFail<PipelineRunView | Failure>(response);
}

export async function retryPipeline(
  id: string,
  useCurrentDefinition = false,
  idempotencyKey?: string,
): Promise<PipelineRunAccepted | Failure> {
  const response = await post(
    `${runPath(id)}/retry`,
    requestBody('RerunPipeline', { useCurrentDefinition, idempotencyKey }),
  );
  return readOrFail<PipelineRunAccepted | Failure>(response);
}
