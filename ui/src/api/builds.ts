// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * The build domain: repository credentials, configurations, runs, transcripts and releases.
 *
 * <p>A run is asynchronous by contract - the start answers 202 with an id, and the transcript is read with a
 * cursor (`after`) so a reopened drawer resumes rather than replays. A release is the second hop: it takes a
 * succeeded run's collected artifacts to one managed agent, and its terminal is read the same way.
 */

import { requestBody } from './contract';
import type { ApiCallPath } from './routes';
import {
  DEFAULT_PAGE_SIZE,
  answered,
  call,
  classify,
  isFailure,
  jsonOrFail,
  noContent,
  pageUrl,
  post,
  write,
  type Failure,
  type Page,
  withQuery,
} from './core';

export type RepositoryKind = 'GIT' | 'SVN';

/** The checkout depth an SVN row stores; `infinity` is the full tree and is also what a null stores. */
export type SvnDepth = 'infinity' | 'empty' | 'files' | 'immediates';

export interface BuildRepositoryView {
  id: string;
  kind: RepositoryKind;
  url: string | null;
  svnUrl: string | null;
  username: string | null;
  svnUsername: string | null;
  svnTrustAnchor: string | null;
  svnDepth: SvnDepth | null;
  createdBy: string;
  /** The readable name behind `createdBy`; null when no account answers, so the id stays the handle. */
  createdByName?: string | null;
  createdAtEpochMillis: number;
}

/** The URL the row is known by, whichever protocol it speaks. */
export function repositoryUrl(repository: BuildRepositoryView): string {
  return (repository.kind === 'SVN' ? repository.svnUrl : repository.url) ?? '';
}

/** The username the row authenticates as, whichever protocol it speaks. */
export function repositoryUsername(repository: BuildRepositoryView): string {
  return (repository.kind === 'SVN' ? repository.svnUsername : repository.username) ?? '';
}

/**
 * `password` and `privateKey` are alternatives; neither is ever read back. The git fields and the svn fields
 * are alternatives selected by `kind`, exactly as the control plane refuses a mixed body.
 */
export interface BuildRepositoryWrite {
  kind?: RepositoryKind;
  url?: string;
  username?: string;
  password?: string;
  privateKey?: string;
  svnUrl?: string;
  svnUsername?: string;
  svnTrustAnchor?: string;
  svnDepth?: SvnDepth;
}

export type BuildType = 'SHELL' | 'DOCKER';

export interface BuildConfigView {
  id: string;
  name: string;
  type: BuildType;
  repositoryId: string;
  branch: string;
  buildCommand: string | null;
  dockerfile: string | null;
  imageTag: string | null;
  artifactPaths: string[];
  retentionDays: number;
  scheduleCron: string | null;
  newCommitOnly: boolean;
  updatedAtEpochMillis: number;
}

/** The write carries the snapshot the operator read on an edit; the control plane refuses a lost race. */
export interface BuildConfigWrite {
  name: string;
  repositoryId: string;
  branch: string;
  buildCommand?: string;
  type?: BuildType;
  dockerfile?: string;
  imageTag?: string;
  artifactPaths: string[];
  retentionDays: number;
  scheduleCron?: string;
  newCommitOnly?: boolean;
  updatedAtEpochMillis?: number;
}

export type BuildRunStatus =
  'QUEUED' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'CANCELLED' | 'UP_TO_DATE';

export interface BuildChunk {
  sequence: number;
  stream: string;
  text: string;
}

export interface BuildRunSummary {
  id: string;
  buildNo: number;
  status: BuildRunStatus;
  exitCode: number | null;
  failureReason: string | null;
  commitSha: string | null;
  sourceRevision: string | null;
  runnerId: string;
  requestedBy: string;
  requestedAtEpochMillis: number;
  startedAtEpochMillis: number | null;
  finishedAtEpochMillis: number | null;
}

export interface BuildRunView extends BuildRunSummary {
  configId: string;
  logTruncated: boolean;
  chunks: BuildChunk[];
}

export type ReleaseStatus = 'RUNNING' | 'SUCCEEDED' | 'PARTIAL' | 'FAILED' | 'CANCELLED';

export type ReleaseTargetStatus = 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'CANCELLED';

/** One target row of a release batch. */
export interface BuildReleaseTargetView {
  id: string;
  agentId: string;
  rootId: string;
  targetPath: string;
  replaceExisting: boolean;
  status: ReleaseTargetStatus;
  artifactCount: number;
  artifactBytes: number;
  startedAtEpochMillis: number | null;
  finishedAtEpochMillis: number | null;
  failureReason: string | null;
  failureDetail: string | null;
}

export interface BuildReleaseView {
  id: string;
  configId: string;
  runId: string;
  status: ReleaseStatus;
  targetCount: number;
  succeededCount: number;
  failedCount: number;
  preScriptId: string | null;
  postScriptId: string | null;
  requestedBy: string;
  requestedAtEpochMillis: number;
  finishedAtEpochMillis: number | null;
  artifactCount: number;
  artifactBytes: number;
  failureReason: string | null;
  failureDetail: string | null;
  targets: BuildReleaseTargetView[];
}

export interface BuildReleaseTargetWrite {
  targetAgentId: string;
  rootId: string;
  path: string;
  replaceExisting?: boolean;
}

export interface BuildReleaseWrite {
  targets: BuildReleaseTargetWrite[];
  preScriptId?: string;
  postScriptId?: string;
}

export type ReleaseStepKind =
  'PRE_SCRIPT' | 'PULL' | 'CAPTURE' | 'PUSH' | 'DELETE' | 'POST_SCRIPT' | 'FINISH';

export type ReleaseStepStatus = 'SUCCEEDED' | 'FAILED' | 'SKIPPED';

/** One structured step of a release batch; a shared pull carries no target. */
export interface BuildReleaseStepView {
  sequence: number;
  targetId: string | null;
  agentId: string | null;
  rootId: string | null;
  targetPath: string | null;
  step: ReleaseStepKind;
  status: ReleaseStepStatus;
  detail: string | null;
  occurredAtEpochMillis: number;
}

export interface StartedRun {
  runId: string;
}

export interface StartedRelease {
  releaseId: string;
}

export async function listBuildRepositories(
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<BuildRepositoryView> | Failure> {
  const response = await call(pageUrl('/api/v1/git-repositories', current, size));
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
  return body as Page<BuildRepositoryView>;
}

export async function createBuildRepository(
  request: BuildRepositoryWrite,
): Promise<BuildRepositoryView | Failure> {
  const response = await post('/api/v1/git-repositories', requestBody('CreateRepository', request));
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
  return body as BuildRepositoryView;
}

export async function deleteBuildRepository(id: string): Promise<{ id: string } | Failure> {
  const response = await write('DELETE', `/api/v1/git-repositories/${id}`);
  if (isFailure(response)) {
    return response;
  }
  return response.ok ? { id } : classify(response, await answered(response));
}

export async function listBuildConfigs(
  current = 1,
  size = DEFAULT_PAGE_SIZE,
  query?: string,
): Promise<Page<BuildConfigView> | Failure> {
  const response = await call(withQuery(pageUrl('/api/v1/build-configs', current, size), query));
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
  return body as Page<BuildConfigView>;
}

/**
 * The contract has no single-config read, so a deep link (`#/builds/configs/<id>/...`) walks the config
 * pages until it finds the id. The walk is bounded: a stale link should end in a sentence, not scan a huge
 * tenant forever.
 */
export async function readBuildConfig(configId: string): Promise<BuildConfigView | Failure> {
  const size = 100;
  const maxPages = 20;
  let current = 1;
  for (;;) {
    const page = await listBuildConfigs(current, size);
    if (isFailure(page)) {
      return page;
    }
    const found = page.records.find((config) => config.id === configId);
    if (found !== undefined) {
      return found;
    }
    if (current >= page.pages || current >= maxPages) {
      return {
        kind: 'unknown',
        code: 'NOT_FOUND',
        // detail leads in the alert, so the conclusion comes first and the longer explanation second.
        message: { key: 'builds.detail.notFoundBody' },
        detail: { key: 'builds.detail.notFound' },
      };
    }
    current += 1;
  }
}

export async function createBuildConfig(
  request: BuildConfigWrite,
): Promise<BuildConfigView | Failure> {
  const response = await post('/api/v1/build-configs', requestBody('SaveConfig', request));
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
  return body as BuildConfigView;
}

export async function updateBuildConfig(
  id: string,
  request: BuildConfigWrite & { updatedAtEpochMillis: number },
): Promise<BuildConfigView | Failure> {
  const response = await write(
    'PUT',
    `/api/v1/build-configs/${id}`,
    requestBody('SaveConfig', request),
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
  return body as BuildConfigView;
}

export async function deleteBuildConfig(id: string): Promise<{ id: string } | Failure> {
  const response = await write('DELETE', `/api/v1/build-configs/${id}`);
  if (isFailure(response)) {
    return response;
  }
  return response.ok ? { id } : classify(response, await answered(response));
}

/**
 * The webhook door's operator side. Setting a secret on a configuration that already has a door is
 * rotation - one route, one row. Neither answer carries the secret back, and no route reads door state:
 * whether a door is installed is known from this call's receipt and the audit chain, not from a read.
 */
export async function setBuildHook(configId: string, secret: string): Promise<true | Failure> {
  return noContent(
    await write(
      'PUT',
      `/api/v1/build-configs/${configId}/hook`,
      requestBody('SecretBody', { secret }),
    ),
  );
}

export async function clearBuildHook(configId: string): Promise<true | Failure> {
  return noContent(await write('DELETE', `/api/v1/build-configs/${configId}/hook`));
}

export async function listBuildRuns(
  configId: string,
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<BuildRunSummary> | Failure> {
  const response = await call(
    pageUrl(`/api/v1/build-configs/${configId}/runs` as ApiCallPath, current, size),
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
  return body as Page<BuildRunSummary>;
}

/** `push` uploads the tagged image after a successful container build; it is refused for a shell build. */
export async function startBuildRun(
  configId: string,
  request: { runnerId?: string; push?: boolean } = {},
): Promise<StartedRun | Failure> {
  const response = await post(
    `/api/v1/build-configs/${configId}/runs`,
    requestBody('StartRun', request),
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
  return body as StartedRun;
}

/** `after` is the last sequence the drawer holds; the transcript resumes rather than replays. */
export async function viewBuildRun(
  configId: string,
  runId: string,
  after = 0,
  limit = 500,
): Promise<BuildRunView | Failure> {
  const response = await call(
    `/api/v1/build-configs/${configId}/runs/${runId}?after=${after}&limit=${limit}`,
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
  return body as BuildRunView;
}

export async function cancelBuildRun(
  configId: string,
  runId: string,
): Promise<{ id: string } | Failure> {
  const response = await write('DELETE', `/api/v1/build-configs/${configId}/runs/${runId}`);
  if (isFailure(response)) {
    return response;
  }
  return response.ok ? { id: runId } : classify(response, await answered(response));
}

export async function listBuildReleases(
  configId: string,
  runId: string,
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<BuildReleaseView> | Failure> {
  const response = await call(
    pageUrl(
      `/api/v1/build-configs/${configId}/runs/${runId}/releases` as ApiCallPath,
      current,
      size,
    ),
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
  return body as Page<BuildReleaseView>;
}

export async function startBuildRelease(
  configId: string,
  runId: string,
  request: BuildReleaseWrite,
): Promise<StartedRelease | Failure> {
  const response = await post(
    `/api/v1/build-configs/${configId}/runs/${runId}/releases`,
    requestBody('StartRelease', request),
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
  return body as StartedRelease;
}

/** Files an operator's request to stop a running release. 202 means the flag was set, not that a push stopped. */
export async function cancelBuildRelease(releaseId: string): Promise<BuildReleaseView | Failure> {
  const response = await post(`/api/v1/build-releases/${releaseId}/cancel`, {});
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
  return body as BuildReleaseView;
}

export async function viewBuildRelease(
  configId: string,
  runId: string,
  releaseId: string,
): Promise<BuildReleaseView | Failure> {
  const response = await call(
    `/api/v1/build-configs/${configId}/runs/${runId}/releases/${releaseId}`,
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
  return body as BuildReleaseView;
}

/**
 * The configuration's releases across its runs, newest first. The rollback entry point reads this because
 * the previous successful batch may belong to a run that has left the recent-runs window.
 */
export async function listConfigBuildReleases(
  configId: string,
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<BuildReleaseView> | Failure> {
  const response = await call(
    pageUrl(`/api/v1/build-configs/${configId}/releases` as ApiCallPath, current, size),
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
  return body as Page<BuildReleaseView>;
}

/** One rollback attempt: which release, how many targets, and how it ended. */
export type ReleaseRollbackStatus = 'RUNNING' | 'SUCCEEDED' | 'PARTIAL' | 'FAILED';

export interface BuildReleaseRollbackView {
  id: string;
  batchId: string;
  status: ReleaseRollbackStatus;
  targetCount: number;
  succeededCount: number;
  failedCount: number;
  requestedBy: string;
  requestedAtEpochMillis: number;
  finishedAtEpochMillis: number | null;
}

/**
 * Takes a terminal release's files back. `confirm` must be the selected target ids joined by commas: the
 * control plane refuses a request whose echo does not name what it asked for, so "roll this back" cannot
 * be one click away from "roll those three machines back".
 */
export async function rollbackBuildRelease(
  releaseId: string,
  targetIds: string[],
  confirm: string,
): Promise<BuildReleaseRollbackView | Failure> {
  const response = await post(
    `/api/v1/build-releases/${releaseId}/rollback`,
    requestBody('RollbackBody', { targetIds, confirm }),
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
  return body as BuildReleaseRollbackView;
}

/** The rollback attempts of one release, newest first. */
export async function listBuildReleaseRollbacks(
  releaseId: string,
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<BuildReleaseRollbackView> | Failure> {
  const response = await call(
    pageUrl(`/api/v1/build-releases/${releaseId}/rollbacks`, current, size),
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
  return body as Page<BuildReleaseRollbackView>;
}

/** `after` is the last sequence the drawer holds; the log resumes rather than replays. */
export async function listBuildReleaseSteps(
  configId: string,
  runId: string,
  releaseId: string,
  options: { targetId?: string; after?: number; limit?: number } = {},
): Promise<BuildReleaseStepView[] | Failure> {
  const after = options.after ?? 0;
  const limit = options.limit ?? 200;
  const target =
    options.targetId === undefined ? '' : `&targetId=${encodeURIComponent(options.targetId)}`;
  const response = await call(
    `/api/v1/build-configs/${configId}/runs/${runId}/releases/${releaseId}/steps?after=${after}&limit=${limit}${target}`,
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
  return body as BuildReleaseStepView[];
}
