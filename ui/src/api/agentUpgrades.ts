// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { ApiCallPath } from './routes';
import { answered, call, classify, isFailure, jsonOrFail, write, type Failure } from './core';
import { requestBody } from './contract';

export interface UpgradeAgent {
  id: string;
  name: string;
  agentVersion: string | null;
  lastSeenAtEpochMillis: number | null;
}

export interface AgentUpgradeTarget {
  version: string;
  packageName: string;
}

export interface AgentUpgrade {
  id: string;
  agentId: string;
  packageName: string;
  fromVersion: string;
  toVersion: string;
  status: string;
  detail: string;
  createdAtEpochMillis: number;
  updatedAtEpochMillis: number;
}

export async function opsAgents(): Promise<UpgradeAgent[] | Failure> {
  const response = await call('/api/v1/ops/agents');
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
  return body as UpgradeAgent[];
}

export async function listOpsUpgrades(): Promise<AgentUpgrade[] | Failure> {
  const response = await call('/api/v1/ops/upgrades?limit=50');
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
  return body as AgentUpgrade[];
}

export async function listAgentUpgrades(agentId: string): Promise<AgentUpgrade[] | Failure> {
  const response = await call(`/api/v1/agents/${agentId}/upgrades?limit=30` as ApiCallPath);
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
  return body as AgentUpgrade[];
}

/** The channel's newest agent release for this machine, shown as 当前 → 目标. */
export async function agentUpgradeTarget(agentId: string): Promise<AgentUpgradeTarget | Failure> {
  const response = await call(`/api/v1/agents/${agentId}/upgrade/target` as ApiCallPath);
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
  return body as AgentUpgradeTarget;
}

/** The target version is the channel's newest agent release, so the request carries no version. */
export async function precheckAgentUpgrade(agentId: string): Promise<AgentUpgrade | Failure> {
  const response = await write('POST', `/api/v1/agents/${agentId}/upgrade/precheck` as ApiCallPath);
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
  return body as AgentUpgrade;
}

export async function startAgentUpgrade(
  agentId: string,
  upgradeId: string,
): Promise<AgentUpgrade | Failure> {
  const response = await write(
    'POST',
    `/api/v1/agents/${agentId}/upgrade` as ApiCallPath,
    requestBody('AgentUpgradeStartBody', { upgradeId }),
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
  return body as AgentUpgrade;
}
