// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

export type PipelineRunStatus =
  | 'QUEUED'
  | 'RUNNING'
  | 'PAUSED'
  | 'CANCELLING'
  | 'SUCCEEDED'
  | 'FAILED'
  | 'CANCELLED'
  | 'PARTIAL'
  | 'ABNORMAL';

export type PipelineStageStatus =
  | 'PENDING'
  | 'QUEUED'
  | 'RUNNING'
  | 'WAITING_APPROVAL'
  | 'SUCCEEDED'
  | 'FAILED'
  | 'SKIPPED'
  | 'CANCELLED'
  | 'PARTIAL'
  | 'ABNORMAL';

export type PipelineStageKind = 'BUILD' | 'SCRIPT' | 'RELEASE' | 'NOTIFY' | 'APPROVAL' | 'PIPELINE';
export type PipelineNotificationStatus = 'PENDING' | 'SENT' | 'DEAD' | 'CANCELLED';
export type PipelineFailurePolicy = 'STOP' | 'CONTINUE' | 'STOP_PIPELINE' | 'STOP_BRANCH';
export type PipelineRunIf = 'ON_SUCCESS' | 'ON_FAILURE' | 'ALWAYS';
export type PipelineTriggerSource =
  'MANUAL' | 'CRON' | 'HOOK' | 'RERUN' | 'CHAIN' | 'PIPELINE' | 'API';
export type PipelineQueueState = 'WAITING' | 'ADMITTED' | 'EXPIRED' | 'CANCELLED';
export type PipelineExecutionMode = 'EXECUTE' | 'DRY_RUN';
export type PipelineStageRowRole = 'AGGREGATE' | 'ATTEMPT';
export type PipelineTriggerKind = 'CRON' | 'HOOK';
export type PipelineChainOnStatus =
  'SUCCEEDED' | 'FAILED' | 'PARTIAL' | 'ABNORMAL' | 'CANCELLED' | 'ANY';
export type PipelineChainOnBusy = 'SKIP' | 'QUEUE';
export type PipelineChainEventState =
  'PENDING' | 'CLAIMED' | 'STARTED' | 'SKIPPED' | 'FAILED' | 'EXPIRED';
export type PipelineCancelOutcome =
  'ACCEPTED' | 'CANCELLING' | 'ALREADY_TERMINAL' | 'RUN_NOT_CANCELLABLE';

export interface PipelineReleaseTargetConfig {
  agentId: string;
  rootId: string;
  path: string;
  replaceExisting: boolean;
  upstreamStageKey?: string | null;
}

export interface PipelineStageConfig {
  buildConfigId?: string | null;
  scriptId?: string | null;
  agentId?: string | null;
  agentIds?: string[];
  variables?: Record<string, string>;
  secretRefs?: Record<string, string>;
  environment?: Record<string, string>;
  upstreamStageKey?: string | null;
  upstreamStageKeys?: string[];
  targets?: PipelineReleaseTargetConfig[];
  preScriptId?: string | null;
  postScriptId?: string | null;
  channelId?: string | null;
  templateId?: string | null;
  approverIds?: string[];
  approvalTimeoutSeconds?: number | null;
  approvalTimeoutAction?: 'FAIL' | null;
}

export type PipelineValueType = 'STRING' | 'NUMBER' | 'BOOLEAN' | 'JSON' | 'SECRET';

export interface PipelineParameter {
  name: string;
  type: PipelineValueType;
  required: boolean;
  default?: unknown;
  enum?: string[];
  description?: string;
  secret: boolean;
}

export interface PipelineConcurrency {
  key?: string | null;
  maxActiveRuns: number;
  maxActiveStages?: number | null;
  onLimit: 'QUEUE' | 'SKIP' | 'FAIL';
  queueTtlSeconds: number;
  priority: number;
}

export interface PipelineDefinitionOptions {
  formatVersion: number;
  maxParallelStages: number;
  maxParallelInstances: number;
  defaultFailurePolicy: PipelineFailurePolicy;
  runTimeoutSeconds: number;
  parameters?: PipelineParameter[];
  concurrency?: PipelineConcurrency | null;
}

export interface PipelineDependency {
  stageKey: string;
  when?: string;
}

export interface PipelineJoin {
  mode: 'ALL' | 'ANY' | 'QUORUM';
  quorum?: number | null;
  cancelRemaining: boolean;
}

export interface PipelineRetry {
  maxAttempts: number;
  backoff: 'FIXED' | 'EXPONENTIAL';
  initialDelaySeconds: number;
  maxDelaySeconds: number;
  retryOn: Array<'FAILED' | 'TIMEOUT' | 'ABNORMAL'>;
  retryIf?: string | null;
}

export interface PipelineMatrix {
  axes: Record<string, unknown>;
  include?: Array<Record<string, unknown>>;
  exclude?: Array<Record<string, unknown>>;
  maxInstances: number;
  failureMode: 'ALL' | 'QUORUM' | 'ANY';
  quorum?: number | null;
  maxFailures?: number | null;
  collect: 'LIST' | 'MAP' | 'FIRST';
}

export interface PipelineRepeat {
  mode: 'FOR_EACH' | 'WHILE';
  items?: string | null;
  when?: string | null;
  breakWhen?: string | null;
  maxIterations: number;
  maxParallel: number;
  collect?: string | null;
  failureMode: 'ALL' | 'QUORUM' | 'ANY';
  maxFailures?: number | null;
}

export interface PipelineSubPipeline {
  definitionId: string;
  version?: number | null;
  mode: 'SYNC' | 'ASYNC';
  parameters?: Record<string, string>;
  outputMapping?: Record<string, string>;
  artifactMapping?: Record<string, string>;
  cancelChildren?: boolean | null;
}

export interface PipelineOutput {
  name: string;
  type: PipelineValueType;
  from: string;
  secret: boolean;
  description?: string;
  schema?: Record<string, unknown>;
  collect: 'LIST' | 'MAP' | 'FIRST';
}

export interface PipelineApprovalPolicy {
  scope: 'PIPELINE' | 'BRANCH';
  quorum: number;
  onReject: string;
}

export interface PipelineStageDefinitionView {
  stageKey: string;
  kind: PipelineStageKind;
  positionIndex: number;
  configVersion: number;
  config: PipelineStageConfig;
  configJson: string;
  failurePolicy: PipelineFailurePolicy;
  runIf: PipelineRunIf;
  timeoutSeconds: number;
  enabled: boolean;
  parallelGroup: string | null;
  dependsOn?: PipelineDependency[];
  when?: string | null;
  join?: PipelineJoin | null;
  retry?: PipelineRetry | null;
  matrix?: PipelineMatrix | null;
  repeat?: PipelineRepeat | null;
  pipeline?: PipelineSubPipeline | null;
  outputs?: PipelineOutput[];
  concurrencyKey?: string | null;
  approval?: PipelineApprovalPolicy | null;
}

export interface PipelineDefinitionView {
  id: string;
  name: string;
  description: string;
  enabled: boolean;
  definitionVersion: number;
  formatVersion: number;
  maxParallelStages: number;
  maxParallelInstances: number;
  graphEditorEnabled: boolean;
  defaultFailurePolicy: PipelineFailurePolicy;
  runTimeoutSeconds: number;
  parameters: PipelineParameter[];
  concurrency: PipelineConcurrency | null;
  nextRunNo: number;
  createdAtEpochMillis: number;
  updatedAtEpochMillis: number;
  stages: PipelineStageDefinitionView[];
}

export interface PipelineDefinitionSummaryView {
  id: string;
  name: string;
  enabled: boolean;
  definitionVersion: number;
  formatVersion: number;
  maxParallelStages: number;
  graphEditorEnabled: boolean;
  lastRunStatus: PipelineRunStatus | null;
  activeRunId: string | null;
  lastRunAtEpochMillis: number | null;
  updatedAtEpochMillis: number;
}

export interface PipelineStageWrite {
  stageKey: string;
  kind: PipelineStageKind;
  positionIndex: number;
  configVersion?: number;
  config: PipelineStageConfig;
  failurePolicy?: PipelineFailurePolicy;
  runIf?: PipelineRunIf;
  timeoutSeconds?: number;
  enabled?: boolean;
  parallelGroup?: string | null;
  dependsOn?: PipelineDependency[] | null;
  when?: string | null;
  join?: PipelineJoin | null;
  retry?: PipelineRetry | null;
  matrix?: PipelineMatrix | null;
  repeat?: PipelineRepeat | null;
  pipeline?: PipelineSubPipeline | null;
  outputs?: PipelineOutput[] | null;
  concurrencyKey?: string | null;
  approval?: PipelineApprovalPolicy | null;
}

export interface PipelineWrite {
  name: string;
  description?: string;
  enabled?: boolean;
  formatVersion?: number;
  maxParallelStages?: number;
  maxParallelInstances?: number;
  defaultFailurePolicy?: PipelineFailurePolicy;
  runTimeoutSeconds?: number;
  parameters?: PipelineParameter[];
  concurrency?: PipelineConcurrency | null;
  stages: PipelineStageWrite[];
}

export interface PipelineDefinitionDraft extends PipelineWrite {
  formatVersion: number;
  maxParallelStages: number;
  maxParallelInstances: number;
  defaultFailurePolicy: PipelineFailurePolicy;
  runTimeoutSeconds: number;
  parameters: PipelineParameter[];
  concurrency: PipelineConcurrency | null;
}

export interface PipelineValidationResult {
  valid: boolean;
  formatVersion: number;
  warnings: string[];
}

export interface PipelineRunAccepted {
  id: string;
}
