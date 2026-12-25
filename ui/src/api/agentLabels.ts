// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { answered, call, classify, isFailure, jsonOrFail, write, type Failure } from './core';
import { requestBody } from './contract';
import type { ApiCallPath } from './routes';

export interface AgentLabel {
  agentId: string;
  key: string;
  value: string;
  updatedAtEpochMillis: number;
}

export async function listAgentLabels(): Promise<AgentLabel[] | Failure> {
  const response = await call('/api/v1/agent-labels');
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
  return body as AgentLabel[];
}

export async function setAgentLabel(
  agentId: string,
  key: string,
  value: string,
): Promise<AgentLabel | Failure> {
  const response = await write(
    'PUT',
    `/api/v1/agents/${agentId}/labels/${encodeURIComponent(key)}` as ApiCallPath,
    requestBody('LabelBody', { value }),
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
  return body as AgentLabel;
}

export async function deleteAgentLabel(agentId: string, key: string): Promise<true | Failure> {
  const response = await write(
    'DELETE',
    `/api/v1/agents/${agentId}/labels/${encodeURIComponent(key)}` as ApiCallPath,
  );
  if (isFailure(response)) {
    return response;
  }
  return response.status === 204 ? true : classify(response, await answered(response));
}
