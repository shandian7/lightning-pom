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
  write,
  type Failure,
  type Page,
} from './core';
import type { ApiCallPath } from './routes';

export type PipelineRunStatus =
  | 'QUEUED'
  | 'RUNNING'
  | 'PAUSED'
  | 'SUCCEEDED'
  | 'FAILED'
  | 'CANCELLED'
  | 'PARTIAL'
  | 'ABNORMAL';

export type PipelineStageStatus =
  | 'QUEUED'
  | 'RUNNING'
  | 'WAITING_APPROVAL'
  | 'SUCCEEDED'
  | 'FAILED'
  | 'SKIPPED'
  | 'CANCELLED'
  | 'PARTIAL'
  | 'ABNORMAL';

export type PipelineStageKind = 'BUILD' | 'SCRIPT' | 'RELEASE' | 'NOTIFY' | 'APPROVAL';
export type PipelineNotificationStatus = 'PENDING' | 'SENT' | 'DEAD' | 'CANCELLED';
export type PipelineFailurePolicy = 'STOP' | 'CONTINUE';
export type PipelineRunIf = 'ON_SUCCESS' | 'ON_FAILURE' | 'ALWAYS';
export type PipelineTriggerSource = 'MANUAL' | 'CRON' | 'HOOK' | 'RERUN';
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
  variables?: Record<string, string>;
  secretRefs?: Record<string, string>;
  environment?: Record<string, string>;
  upstreamStageKey?: string | null;
  targets?: PipelineReleaseTargetConfig[];
  preScriptId?: string | null;
  postScriptId?: string | null;
  channelId?: string | null;
  templateId?: string | null;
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
}

export interface PipelineDefinitionView {
  id: string;
  name: string;
  description: string;
  enabled: boolean;
  definitionVersion: number;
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
}

export interface PipelineWrite {
  name: string;
  description?: string;
  enabled?: boolean;
  stages: PipelineStageWrite[];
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
  }>;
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
}

export interface PipelineStageView {
  stageRunId: string;
  stageKey: string;
  attempt: number;
  status: PipelineStageStatus;
  configVersion: number;
  configJson: string;
  resolvedConfigJson: string;
  targetKind: 'AGENT' | 'RUNNER' | 'CHANNEL' | null;
  targetId: string | null;
  upstreamStageRunId: string | null;
  buildRunId: string | null;
  releaseBatchId: string | null;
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
): Promise<Page<PipelineDefinitionSummaryView> | Failure> {
  const query = new URLSearchParams({ current: String(current), size: String(size) });
  if (name) query.set('name', name);
  if (enabled !== undefined) query.set('enabled', String(enabled));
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
): Promise<PipelineRunAccepted | Failure> {
  const response = await post(
    `${definitionPath(id)}/runs`,
    requestBody('StartPipelineRun', { triggerSource: 'MANUAL', idempotencyKey }),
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

export async function getPipelineRun(id: string): Promise<PipelineRunView | Failure> {
  const response = await call(runPath(id));
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineRunView | Failure;
}

export async function listPipelineStages(id: string): Promise<PipelineStageView[] | Failure> {
  const response = await call(`${runPath(id)}/stages`);
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineStageView[] | Failure;
}

export async function getPipelineLogs(
  id: string,
  stageRunId: string,
  afterSeq = 1,
  limit = 200,
): Promise<PipelineLogView | Failure> {
  const query = new URLSearchParams({ afterSeq: String(afterSeq), limit: String(limit) });
  const response = await call(`${runPath(id)}/stages/${stageRunId}/logs?${query}`);
  if (isFailure(response)) return response;
  if (!response.ok) return classify(response, await answered(response));
  return (await jsonOrFail(response)) as PipelineLogView | Failure;
}

export async function listPipelineArtifacts(id: string): Promise<PipelineArtifactView[] | Failure> {
  const response = await call(`${runPath(id)}/artifacts`);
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
