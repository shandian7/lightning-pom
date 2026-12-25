// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { requestBody } from '../contract';
import { DEFAULT_PAGE_SIZE, call, noContent, write, type Failure, type Page } from '../core';
import type { ApiCallPath } from '../routes';
import { definitionPath, readOrFail, runPath } from './codec';
import type {
  PipelineChainEventState,
  PipelineChainOnBusy,
  PipelineChainOnStatus,
  PipelineRunStatus,
} from './types';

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

export async function listPipelineChains(
  definitionId: string,
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<PipelineChainView> | Failure> {
  const query = new URLSearchParams({ current: String(current), size: String(size) });
  const response = await call(`${definitionPath(definitionId)}/chains?${query}`);
  return readOrFail<Page<PipelineChainView> | Failure>(response);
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
  return readOrFail<PipelineChainView | Failure>(response);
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
  return readOrFail<PipelineChainView | Failure>(response);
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
  return readOrFail<Page<PipelineChainEventView> | Failure>(response);
}

export async function listPipelineChainEventsForChain(
  chainId: string,
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<PipelineChainEventView> | Failure> {
  const query = new URLSearchParams({ current: String(current), size: String(size) });
  const response = await call(`/api/v1/pipeline-chains/${chainId}/events?${query}` as ApiCallPath);
  return readOrFail<Page<PipelineChainEventView> | Failure>(response);
}
