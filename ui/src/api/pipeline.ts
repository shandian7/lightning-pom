import { requestBody } from './contract';
import {
  DEFAULT_PAGE_SIZE,
  answered,
  call,
  classify,
  isFailure,
  jsonOrFail,
  noContent,
  post,
  takeCsrfKey,
  write,
  type Failure,
  type Page,
} from './core';
import type { ApiCallPath } from './routes';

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
  | 'MANUAL'
  | 'CRON'
  | 'HOOK'
  | 'RERUN'
  | 'CHAIN'
  | 'PIPELINE'
  | 'API';
export type PipelineQueueState = 'WAITING' | 'ADMITTED' | 'EXPIRED' | 'CANCELLED';
export type PipelineExecutionMode = 'EXECUTE' | 'DRY_RUN';
export type PipelineStageRowRole = 'AGGREGATE' | 'ATTEMPT';
export type PipelineTriggerKind = 'CRON' | 'HOOK';
export type PipelineChainOnStatus =
  | 'SUCCEEDED'
  | 'FAILED'
  | 'PARTIAL'
  | 'ABNORMAL'
  | 'CANCELLED'
  | 'ANY';
export type PipelineChainOnBusy = 'SKIP' | 'QUEUE';
export type PipelineChainEventState =
  | 'PENDING'
  | 'CLAIMED'
  | 'STARTED'
  | 'SKIPPED'
  | 'FAILED'
  | 'EXPIRED';
export type PipelineCancelOutcome =
  | 'ACCEPTED'
  | 'CANCELLING'
  | 'ALREADY_TERMINAL'
  | 'RUN_NOT_CANCELLABLE';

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

export interface PipelineArtifactView {
  id: string;
  stageRunId: string;
  attempt: number;
  buildRunId: string;
  configId: string;
  buildNo: number;
  runnerId: string;
  artifactRoot: string;
  manifestPath: string;
  manifestSha256: string;
  fileCount: number;
  totalBytes: number;
  expiresAtEpochMillis: number | null;
  status: 'AVAILABLE' | 'EXPIRED';
}

export interface PipelineManifestEntry {
  name: string;
  kind: string;
  sizeBytes: number;
}

export interface PipelineManifestView {
  entries: PipelineManifestEntry[];
  nextAfterPath: string | null;
  hasMore: boolean;
}

export interface PipelineCancelView {
  outcome: PipelineCancelOutcome;
  runId: string;
  status: PipelineRunStatus;
  cancelRequestedAtEpochMillis: number | null;
}

export interface PipelineChainView {
  id: string;
  upstreamDefinitionId: string;
  downstreamDefinitionId: string;
  downstreamDefinitionVersion: number | null;
  parameterMapping: Record<string, string>;
  onStatus: PipelineChainOnStatus;
  whenExpression: string | null;
  onBusy: PipelineChainOnBusy;
  queueTtlSeconds: number;
  grantId: string | null;
  enabled: boolean;
  createdAtEpochMillis: number;
  updatedAtEpochMillis: number;
}

export interface PipelineChainWrite {
  downstreamDefinitionId?: string;
  downstreamDefinitionVersion?: number | null;
  parameterMapping?: Record<string, string>;
  onStatus?: PipelineChainOnStatus;
  whenExpression?: string | null;
  onBusy?: PipelineChainOnBusy;
  queueTtlSeconds?: number;
  grantId?: string | null;
  enabled?: boolean;
}

export interface PipelineChainEventView {
  id: string;
  chainTriggerId: string;
  upstreamRunId: string;
  upstreamDefinitionId: string;
  downstreamDefinitionId: string;
  /** Readable name when this tenant owns the downstream definition; null for a grant-based chain. */
  downstreamPipelineName?: string | null;
  upstreamStatus: PipelineRunStatus;
  onStatus: PipelineChainOnStatus;
  state: PipelineChainEventState;
  reason: string | null;
  downstreamRunId: string | null;
  attempts: number;
  nextAttemptAtEpochMillis: number | null;
  createdAtEpochMillis: number;
  updatedAtEpochMillis: number;
}

export interface PipelineRunAccepted {
  id: string;
}

function definitionPath(id: string): `/api/v1/pipelines/${string}` {
  return `/api/v1/pipelines/${id}` satisfies ApiCallPath;
}

function runPath(id: string): `/api/v1/pipeline-runs/${string}` {
  return `/api/v1/pipeline-runs/${id}` satisfies ApiCallPath;
}

export async function listPipelines(
  current = 1,
  size = DEFAULT_PAGE_SIZE,
  name?: string,
  enabled?: boolean,
  formatVersion?: number,
): Promise<Page<PipelineDefinitionSummaryView> | Failure> {
  const query = new URLSearchParams({ current: String(current), size: String(size) });
  if (name) query.set('name', name);
  if (enabled !== undefined) query.set('enabled', String(enabled));
  if (formatVersion !== undefined) query.set('formatVersion', String(formatVersion));
  const response = await call(`/api/v1/pipelines?${query}`);
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as Page<PipelineDefinitionSummaryView> | Failure;
}

export async function getPipeline(id: string): Promise<PipelineDefinitionView | Failure> {
  const response = await call(definitionPath(id));
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineDefinitionView | Failure;
}

export async function listPipelineRevisions(
  id: string,
  current = 1,
  size = DEFAULT_PAGE_SIZE,
  beforeVersion?: number,
): Promise<Page<PipelineRevisionView> | Failure> {
  const query = new URLSearchParams({ current: String(current), size: String(size) });
  if (beforeVersion !== undefined) query.set('beforeVersion', String(beforeVersion));
  const response = await call(`${definitionPath(id)}/revisions?${query}`);
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as Page<PipelineRevisionView> | Failure;
}

export async function getPipelineRevision(
  id: string,
  version: number,
): Promise<PipelineRevisionView | Failure> {
  const response = await call(`${definitionPath(id)}/revisions/${version}`);
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineRevisionView | Failure;
}

export async function restorePipelineRevision(
  id: string,
  version: number,
  name?: string,
  changeSummary?: string,
): Promise<PipelineDefinitionView | Failure> {
  const response = await post(
    `${definitionPath(id)}/revisions/${version}/restore`,
    requestBody('RestorePipelineRevision', { name, changeSummary }),
  );
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineDefinitionView | Failure;
}

export async function simulatePipeline(
  id: string,
  body: PipelineSimulationRequest = {},
): Promise<PipelineSimulationView | Failure> {
  const response = await post(
    `${definitionPath(id)}/simulate`,
    requestBody('SimulatePipeline', body),
  );
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineSimulationView | Failure;
}

export async function createPipeline(
  body: PipelineWrite,
): Promise<PipelineDefinitionView | Failure> {
  const response = await write('POST', '/api/v1/pipelines', requestBody('SavePipeline', body));
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineDefinitionView | Failure;
}

export async function updatePipeline(
  id: string,
  body: PipelineWrite,
): Promise<PipelineDefinitionView | Failure> {
  const response = await write('PUT', definitionPath(id), requestBody('SavePipeline', body));
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineDefinitionView | Failure;
}

export async function validatePipeline(
  id: string,
  body: PipelineWrite,
): Promise<PipelineValidationResult | Failure> {
  const response = await post(
    `${definitionPath(id)}/validate` as ApiCallPath,
    requestBody('SavePipeline', body),
  );
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineValidationResult | Failure;
}

export async function upgradePipelineFormat(
  id: string,
  toVersion: 2,
): Promise<PipelineDefinitionDraft | Failure> {
  const response = await post(
    `${definitionPath(id)}/upgrade-format` as ApiCallPath,
    requestBody('UpgradePipelineFormat', { toVersion }),
  );
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineDefinitionDraft | Failure;
}

export async function setPipelineEnabled(
  id: string,
  enabled: boolean,
): Promise<PipelineDefinitionView | Failure> {
  const response = await write(
    'PATCH',
    definitionPath(id),
    requestBody('EnabledPipeline', { enabled }),
  );
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineDefinitionView | Failure;
}

export async function copyPipeline(
  id: string,
  name: string,
): Promise<PipelineDefinitionView | Failure> {
  const response = await post(`${definitionPath(id)}/copy`, requestBody('CopyPipeline', { name }));
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineDefinitionView | Failure;
}

export async function deletePipeline(id: string): Promise<true | Failure> {
  return noContent(await write('DELETE', definitionPath(id)));
}

export async function startPipeline(
  id: string,
  idempotencyKey?: string,
  parameters?: Record<string, unknown>,
  priority = 5,
  dryRun = false,
): Promise<PipelineRunAccepted | Failure> {
  const response = await post(
    `${definitionPath(id)}/runs`,
    requestBody('StartPipelineRun', {
      triggerSource: 'MANUAL',
      idempotencyKey,
      ...(parameters === undefined ? {} : { parameters }),
      ...(priority === 5 ? {} : { priority }),
      ...(dryRun ? { dryRun } : {}),
    }),
  );
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineRunAccepted | Failure;
}

export async function listPipelineRuns(
  id: string,
  beforeRunNo?: number,
  limit = 20,
): Promise<PipelineRunHistoryView | Failure> {
  const query = new URLSearchParams({ limit: String(limit) });
  if (beforeRunNo !== undefined) query.set('beforeRunNo', String(beforeRunNo));
  const response = await call(`${definitionPath(id)}/runs?${query}`);
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineRunHistoryView | Failure;
}

export async function getPipelineRun(
  id: string,
): Promise<PipelineRunView | CrossTenantRunView | Failure> {
  const response = await call(runPath(id));
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineRunView | CrossTenantRunView | Failure;
}

export async function getPipelineGraph(id: string): Promise<PipelineGraphView | Failure> {
  const response = await call(`${runPath(id)}/graph`);
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineGraphView | Failure;
}

export interface PipelineExportFile {
  blob: Blob;
  filename: string;
}

export async function exportPipelineDefinition(
  id: string,
  format: 'json' | 'yaml' = 'json',
): Promise<PipelineExportFile | Failure> {
  const response = await call(`${definitionPath(id)}/export?format=${format}`);
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  const disposition = response.headers.get('Content-Disposition') ?? '';
  const filename = /filename="?([^";]+)"?/.exec(disposition)?.[1] ?? `${id}.${format}`;
  return { blob: await response.blob(), filename };
}

export async function importPipelineDefinition(
  file: File,
): Promise<PipelineDefinitionView | Failure> {
  const key = await takeCsrfKey();
  if (isFailure(key)) return key;
  const body = new FormData();
  body.append('file', file);
  const response = await call('/api/v1/pipelines/import', {
    method: 'POST',
    headers: { [key.headerName]: key.token },
    body,
  });
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineDefinitionView | Failure;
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
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineStageView[] | Failure;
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
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineLogView | Failure;
}

export async function listPipelineArtifacts(
  id: string,
  stageRunId?: string,
  attempt?: number,
): Promise<PipelineArtifactView[] | Failure> {
  const query = new URLSearchParams();
  if (stageRunId) query.set('stageRunId', stageRunId);
  if (attempt !== undefined) query.set('attempt', String(attempt));
  const suffix = query.size > 0 ? `?${query}` : '';
  const response = await call(`${runPath(id)}/artifacts${suffix}`);
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineArtifactView[] | Failure;
}

export async function getPipelineManifest(
  id: string,
  artifactId: string,
  afterPath?: string,
  limit = 100,
): Promise<PipelineManifestView | Failure> {
  const query = new URLSearchParams({ limit: String(limit) });
  if (afterPath) query.set('afterPath', afterPath);
  const response = await call(`${runPath(id)}/artifacts/${artifactId}/manifest?${query}`);
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineManifestView | Failure;
}

export async function downloadPipelineArtifact(
  id: string,
  artifactId: string,
  path: string,
): Promise<{ blob: Blob; filename: string } | Failure> {
  const response = await call(
    `${runPath(id)}/artifacts/${artifactId}/download?path=${encodeURIComponent(path)}`,
    undefined,
    { timeoutMillis: 0 },
  );
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  const disposition = response.headers.get('Content-Disposition') ?? '';
  const named = /filename="([^"]+)"/.exec(disposition);
  return { blob: await response.blob(), filename: named?.[1] ?? path };
}

export async function approvePipelineStage(
  runId: string,
  stageRunId: string,
  comment?: string,
): Promise<PipelineApprovalView | Failure> {
  const response = await post(`${runPath(runId)}/stages/${stageRunId}/approve` as ApiCallPath, {
    comment,
  });
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineApprovalView | Failure;
}

export async function rejectPipelineStage(
  runId: string,
  stageRunId: string,
  comment?: string,
): Promise<PipelineApprovalView | Failure> {
  const response = await post(`${runPath(runId)}/stages/${stageRunId}/reject` as ApiCallPath, {
    comment,
  });
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineApprovalView | Failure;
}

export async function approvePipelineApproval(
  runId: string,
  approvalId: string,
  comment?: string,
): Promise<PipelineApprovalView | Failure> {
  const response = await post(`${runPath(runId)}/approvals/${approvalId}/approve` as ApiCallPath, {
    comment,
  });
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineApprovalView | Failure;
}

export async function rejectPipelineApproval(
  runId: string,
  approvalId: string,
  comment?: string,
): Promise<PipelineApprovalView | Failure> {
  const response = await post(`${runPath(runId)}/approvals/${approvalId}/reject` as ApiCallPath, {
    comment,
  });
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineApprovalView | Failure;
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
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineStageRetryAccepted | Failure;
}

export async function cancelPipelineRun(id: string): Promise<PipelineCancelView | Failure> {
  const response = await post(`${runPath(id)}/cancel`, {});
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineCancelView | Failure;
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
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineRunAccepted | Failure;
}

export async function pausePipelineRun(
  id: string,
  reason?: string,
): Promise<PipelineRunView | Failure> {
  const response = await post(`${runPath(id)}/pause`, requestBody('PausePipeline', { reason }));
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineRunView | Failure;
}

export async function resumePipelineRun(id: string): Promise<PipelineRunView | Failure> {
  const response = await post(`${runPath(id)}/resume`, {});
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineRunView | Failure;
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
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineRunAccepted | Failure;
}

export interface PipelineTemplateStageView extends PipelineStageDefinitionView {}

export interface PipelineTemplateSummaryView {
  id: string;
  name: string;
  description: string;
  templateVersion: number;
  formatVersion: number;
  maxParallelStages: number;
  updatedAtEpochMillis: number;
  shared?: boolean;
}

export type PipelineTemplateResourceType =
  | 'BUILD_CONFIG'
  | 'SCRIPT'
  | 'AGENT'
  | 'CHANNEL'
  | 'SECRET';

export interface PipelineTemplateResourceBinding {
  placeholder: string;
  resourceType: PipelineTemplateResourceType;
  resourceId: string;
}

export interface PipelineTemplatePortableStageConfig {
  buildConfigId?: string | null;
  scriptId?: string | null;
  agentId?: string | null;
  agentIds?: string[];
  variables?: Record<string, string>;
  secretRefs?: Record<string, string>;
  environment?: Record<string, string>;
  upstreamStageKey?: string | null;
  upstreamStageKeys?: string[];
  targets?: Array<{
    agentId: string;
    rootId: string;
    path: string;
    upstreamStageKey?: string | null;
  }>;
  preScriptId?: string | null;
  postScriptId?: string | null;
  channelId?: string | null;
  templateId?: string | null;
  approverIds?: string[];
  approvalTimeoutSeconds?: number | null;
  approvalTimeoutAction?: string | null;
}

export interface PipelineTemplatePortableView {
  name: string;
  description: string;
  formatVersion: number;
  maxParallelStages: number;
  maxParallelInstances: number;
  defaultFailurePolicy: PipelineFailurePolicy;
  runTimeoutSeconds: number;
  parameters: PipelineParameter[];
  concurrency: PipelineConcurrency | null;
  stages: Array<{
    stageKey: string;
    kind: PipelineStageKind;
    positionIndex: number;
    configVersion: number;
    config: PipelineTemplatePortableStageConfig;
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
    outputs?: PipelineOutput[];
    concurrencyKey?: string | null;
    approval?: PipelineApprovalPolicy | null;
  }>;
}

export interface PipelineTemplateView extends PipelineTemplateSummaryView {
  maxParallelInstances: number;
  defaultFailurePolicy: PipelineFailurePolicy;
  runTimeoutSeconds: number;
  parameters: PipelineParameter[];
  concurrency: PipelineConcurrency | null;
  stages: PipelineTemplateStageView[];
  createdAtEpochMillis: number;
}

export interface PipelineTemplateWrite extends PipelineWrite {}

export interface PipelineTemplateUpdate extends PipelineTemplateWrite {
  expectedVersion: number;
}

function templatePath(id: string): ApiCallPath {
  return `/api/v1/pipeline-templates/${id}` as ApiCallPath;
}

export async function listPipelineTemplates(
  current = 1,
  size = DEFAULT_PAGE_SIZE,
  name?: string,
): Promise<Page<PipelineTemplateSummaryView> | Failure> {
  const query = new URLSearchParams({ current: String(current), size: String(size) });
  if (name) query.set('name', name);
  const response = await call(`/api/v1/pipeline-templates?${query}` as ApiCallPath);
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as Page<PipelineTemplateSummaryView> | Failure;
}

export async function getPipelineTemplate(
  id: string,
): Promise<PipelineTemplateView | PipelineTemplatePortableView | Failure> {
  const response = await call(templatePath(id));
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as
    | PipelineTemplateView
    | PipelineTemplatePortableView
    | Failure;
}

export async function createPipelineTemplate(
  body: PipelineTemplateWrite,
): Promise<PipelineTemplateView | Failure> {
  const response = await write('POST', '/api/v1/pipeline-templates' as ApiCallPath, body);
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineTemplateView | Failure;
}

export async function updatePipelineTemplate(
  id: string,
  body: PipelineTemplateUpdate,
): Promise<PipelineTemplateView | Failure> {
  const response = await write('PUT', templatePath(id), body);
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineTemplateView | Failure;
}

export async function deletePipelineTemplate(id: string): Promise<true | Failure> {
  return noContent(await write('DELETE', templatePath(id)));
}

export async function instantiatePipelineTemplate(
  id: string,
  name: string,
  enabled = true,
  resourceBindings: PipelineTemplateResourceBinding[] = [],
  parameterValues: Record<string, unknown> = {},
): Promise<PipelineRunAccepted | Failure> {
  const response = await post(`${templatePath(id)}/instantiate` as ApiCallPath, {
    name,
    enabled,
    resourceBindings,
    parameterValues,
  });
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineRunAccepted | Failure;
}

export type PipelineTemplateShareScope = 'READ' | 'INSTANTIATE';
export type PipelineTemplateShareState = 'PENDING' | 'APPROVED' | 'REVOKED' | 'EXPIRED';

export interface PipelineTemplateShareView {
  id: string;
  tenantId: string;
  /** The owning tenant's registry name; null when no row answers. */
  tenantName?: string | null;
  templateId: string;
  /** Readable name of the shared template; null when the owner has no row this store can read. */
  templateName?: string | null;
  granteeTenantId: string;
  /** The recipient tenant's registry name; null when no row answers, and the id stays readable. */
  granteeTenantName?: string | null;
  scopes: PipelineTemplateShareScope[];
  enabled: boolean;
  approved: boolean;
  expiresAtEpochMillis: number | null;
  createdAtEpochMillis: number;
  updatedAtEpochMillis: number;
}

export interface PipelineTemplateShareWrite {
  granteeTenantId: string;
  scopes: PipelineTemplateShareScope[];
  expiresAtEpochMillis?: number | null;
}

export async function listPipelineTemplateShares(
  direction: 'INBOUND' | 'OUTBOUND',
  state?: PipelineTemplateShareState,
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<PipelineTemplateShareView> | Failure> {
  const query = new URLSearchParams({
    direction,
    current: String(current),
    size: String(size),
  });
  if (state) query.set('state', state);
  const response = await call(`/api/v1/pipeline-template-shares?${query}` as ApiCallPath);
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as Page<PipelineTemplateShareView> | Failure;
}

export async function createPipelineTemplateShare(
  templateId: string,
  body: PipelineTemplateShareWrite,
): Promise<PipelineTemplateShareView | Failure> {
  const response = await write(
    'POST',
    `/api/v1/pipeline-templates/${templateId}/shares` as ApiCallPath,
    body,
  );
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineTemplateShareView | Failure;
}

export async function approvePipelineTemplateShare(
  shareId: string,
): Promise<PipelineTemplateShareView | Failure> {
  const response = await post(
    `/api/v1/pipeline-template-shares/${shareId}/approve` as ApiCallPath,
    {},
  );
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineTemplateShareView | Failure;
}

export async function revokePipelineTemplateShare(
  shareId: string,
): Promise<PipelineTemplateShareView | Failure> {
  const response = await post(
    `/api/v1/pipeline-template-shares/${shareId}/revoke` as ApiCallPath,
    {},
  );
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineTemplateShareView | Failure;
}

export type PipelineGrantDirection = 'INBOUND' | 'OUTBOUND';
export type PipelineGrantScope =
  | 'TRIGGER'
  | 'CALL'
  | 'READ_STATUS'
  | 'READ_OUTPUT'
  | 'READ_ARTIFACT'
  | 'READ_LOG';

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
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as Page<PipelineGrantView> | Failure;
}

export async function createPipelineGrant(
  body: PipelineGrantWrite,
): Promise<PipelineGrantView | Failure> {
  const response = await write('POST', '/api/v1/pipeline-grants' as ApiCallPath, body);
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineGrantView | Failure;
}

export async function approvePipelineGrant(grantId: string): Promise<PipelineGrantView | Failure> {
  const response = await post(`/api/v1/pipeline-grants/${grantId}/approve` as ApiCallPath, {});
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineGrantView | Failure;
}

export async function revokePipelineGrant(grantId: string): Promise<PipelineGrantView | Failure> {
  const response = await post(`/api/v1/pipeline-grants/${grantId}/revoke` as ApiCallPath, {});
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineGrantView | Failure;
}

export async function savePipelineAsTemplate(
  definitionId: string,
  name: string,
  description?: string,
): Promise<PipelineRunAccepted | Failure> {
  const response = await post(`${definitionPath(definitionId)}/templates`, { name, description });
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineRunAccepted | Failure;
}

export interface PipelineTriggerView {
  id: string;
  definitionId: string;
  kind: PipelineTriggerKind;
  cronExpression: string | null;
  timezone: string | null;
  enabled: boolean;
  nextFireAtEpochMillis: number | null;
  lastFiredAtEpochMillis: number | null;
  lastMissedAtEpochMillis: number | null;
  minIntervalSeconds: number;
  updatedAtEpochMillis: number | null;
  secretConfigured: boolean;
}

export interface PipelineTriggerConfiguration {
  trigger: PipelineTriggerView;
  secret: string | null;
}

export async function listPipelineTriggers(
  definitionId: string,
): Promise<PipelineTriggerView[] | Failure> {
  const response = await call(`${definitionPath(definitionId)}/triggers` as ApiCallPath);
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineTriggerView[] | Failure;
}

export async function savePipelineCron(
  definitionId: string,
  body: {
    cronExpression: string;
    timezone: string;
    enabled: boolean;
    minIntervalSeconds: number;
  },
): Promise<PipelineTriggerConfiguration | Failure> {
  const response = await write(
    'PUT',
    `${definitionPath(definitionId)}/triggers/cron` as ApiCallPath,
    body,
  );
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineTriggerConfiguration | Failure;
}

export async function deletePipelineCron(definitionId: string): Promise<true | Failure> {
  return noContent(
    await write('DELETE', `${definitionPath(definitionId)}/triggers/cron` as ApiCallPath),
  );
}

export async function savePipelineHook(
  definitionId: string,
  body: { enabled: boolean; minIntervalSeconds: number },
): Promise<PipelineTriggerConfiguration | Failure> {
  const response = await write(
    'PUT',
    `${definitionPath(definitionId)}/triggers/hook` as ApiCallPath,
    body,
  );
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineTriggerConfiguration | Failure;
}

export async function rotatePipelineHookSecret(
  definitionId: string,
): Promise<PipelineTriggerConfiguration | Failure> {
  const response = await post(
    `${definitionPath(definitionId)}/triggers/hook/rotate-secret` as ApiCallPath,
    {},
  );
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineTriggerConfiguration | Failure;
}

export async function deletePipelineHook(definitionId: string): Promise<true | Failure> {
  return noContent(
    await write('DELETE', `${definitionPath(definitionId)}/triggers/hook` as ApiCallPath),
  );
}

export async function listPipelineChains(
  definitionId: string,
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<PipelineChainView> | Failure> {
  const query = new URLSearchParams({ current: String(current), size: String(size) });
  const response = await call(`${definitionPath(definitionId)}/chains?${query}`);
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as Page<PipelineChainView> | Failure;
}

export async function createPipelineChain(
  definitionId: string,
  body: PipelineChainWrite,
): Promise<PipelineChainView | Failure> {
  const response = await write(
    'POST',
    `${definitionPath(definitionId)}/chains`,
    requestBody('SaveChain', body),
  );
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineChainView | Failure;
}

export async function updatePipelineChain(
  chainId: string,
  body: PipelineChainWrite,
): Promise<PipelineChainView | Failure> {
  const response = await write(
    'PATCH',
    `/api/v1/pipeline-chains/${chainId}`,
    requestBody('SaveChain', body),
  );
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineChainView | Failure;
}

export async function deletePipelineChain(chainId: string): Promise<true | Failure> {
  return noContent(await write('DELETE', `/api/v1/pipeline-chains/${chainId}`));
}

export async function listPipelineChainEvents(
  runId: string,
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<PipelineChainEventView> | Failure> {
  const query = new URLSearchParams({ current: String(current), size: String(size) });
  const response = await call(`${runPath(runId)}/chain-events?${query}`);
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as Page<PipelineChainEventView> | Failure;
}

export async function listPipelineChainEventsForChain(
  chainId: string,
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<PipelineChainEventView> | Failure> {
  const query = new URLSearchParams({ current: String(current), size: String(size) });
  const response = await call(`/api/v1/pipeline-chains/${chainId}/events?${query}` as ApiCallPath);
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as Page<PipelineChainEventView> | Failure;
}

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
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as Page<PipelineQueueItemView> | Failure;
}

export async function admitPipelineQueueItem(
  id: string,
  reason: string,
): Promise<PipelineQueueItemView | Failure> {
  const response = await post(`/api/v1/pipeline-admin/queue/${id}/admit` as ApiCallPath, {
    reason,
  });
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineQueueItemView | Failure;
}

export async function expirePipelineQueueItem(
  id: string,
  reason: string,
): Promise<PipelineQueueItemView | Failure> {
  const response = await post(`/api/v1/pipeline-admin/queue/${id}/expire` as ApiCallPath, {
    reason,
  });
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineQueueItemView | Failure;
}

export async function listPipelineConcurrencyPolicies(
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<PipelineConcurrencyPolicyView> | Failure> {
  const query = new URLSearchParams({ current: String(current), size: String(size) });
  const response = await call(`/api/v1/pipeline-admin/limits?${query}` as ApiCallPath);
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as Page<PipelineConcurrencyPolicyView> | Failure;
}

export async function updatePipelineConcurrencyPolicy(
  body: PipelineConcurrencyPolicyWrite,
): Promise<PipelineConcurrencyPolicyView | Failure> {
  const response = await write('PUT', '/api/v1/pipeline-admin/limits' as ApiCallPath, body);
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineConcurrencyPolicyView | Failure;
}
