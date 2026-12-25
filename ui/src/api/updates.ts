// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { ApiCallPath } from './routes';
import { answered, call, classify, isFailure, jsonOrFail, write, type Failure } from './core';

/** One release the channel knows about; the installer's input, not a path the caller chose. */
export interface ReleaseInfoView {
  component: string;
  version: string;
  packageName: string;
  sha256: string;
  sizeBytes: number;
  signature: string;
  downloadUrl: string;
  notes: string;
  publishedAt: string;
}

/**
 * The three answers are deliberately distinct: UNKNOWN means the source could not be read, and the UI must
 * never render that as "up to date".
 */
export type UpdateStatus = 'UP_TO_DATE' | 'AVAILABLE' | 'UNKNOWN';

export interface PlatformUpdateView {
  status: UpdateStatus;
  currentVersion: string;
  latest: ReleaseInfoView | null;
  detail: string;
}

export interface AgentUpdateView {
  agentId: string;
  name: string;
  currentVersion: string;
  latestVersion: string;
  behind: boolean;
}

export interface UpdateCheckView {
  platform: PlatformUpdateView;
  agents: AgentUpdateView[];
  checkedAt: string;
}

export async function checkUpdates(): Promise<UpdateCheckView | Failure> {
  const response = await call('/api/v1/updates/check' as ApiCallPath);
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
  return body as UpdateCheckView;
}

/** One attempt's progress row. A settled job (`inFlight: false`) is one the UI stops polling. */
export interface UpgradeJobView {
  id: string;
  target: string;
  tenantId: string | null;
  agentId: string | null;
  fromVersion: string;
  toVersion: string;
  stage: string;
  percent: number;
  detail: string;
  packageName: string;
  packageSha256: string;
  createdBy: string;
  createdAt: string;
  updatedAt: string;
  inFlight: boolean;
}

export async function listUpgradeJobs(
  target: 'PLATFORM' | 'AGENT',
  limit = 20,
): Promise<UpgradeJobView[] | Failure> {
  const response = await call(
    `/api/v1/updates/jobs?target=${target}&limit=${limit}` as ApiCallPath,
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
  return body as UpgradeJobView[];
}

/** Starts the platform's own upgrade. The one write that touches the running process. */
export async function startPlatformUpgrade(): Promise<UpgradeJobView | Failure> {
  const response = await write('POST', '/api/v1/updates/platform/jobs' as ApiCallPath);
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
  return body as UpgradeJobView;
}
