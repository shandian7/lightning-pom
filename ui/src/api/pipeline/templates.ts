// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { DEFAULT_PAGE_SIZE, call, noContent, post, write, type Failure, type Page } from '../core';
import type { ApiCallPath } from '../routes';
import { definitionPath, readOrFail } from './codec';
import type {
  PipelineApprovalPolicy,
  PipelineConcurrency,
  PipelineDependency,
  PipelineFailurePolicy,
  PipelineJoin,
  PipelineMatrix,
  PipelineOutput,
  PipelineParameter,
  PipelineRepeat,
  PipelineRetry,
  PipelineRunAccepted,
  PipelineRunIf,
  PipelineStageDefinitionView,
  PipelineStageKind,
  PipelineWrite,
} from './types';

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
  'BUILD_CONFIG' | 'SCRIPT' | 'AGENT' | 'CHANNEL' | 'SECRET';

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
  return readOrFail<Page<PipelineTemplateSummaryView> | Failure>(response);
}

export async function getPipelineTemplate(
  id: string,
): Promise<PipelineTemplateView | PipelineTemplatePortableView | Failure> {
  const response = await call(templatePath(id));
  return readOrFail<PipelineTemplateView | PipelineTemplatePortableView>(response);
}

export async function createPipelineTemplate(
  body: PipelineTemplateWrite,
): Promise<PipelineTemplateView | Failure> {
  const response = await write('POST', '/api/v1/pipeline-templates' as ApiCallPath, body);
  return readOrFail<PipelineTemplateView | Failure>(response);
}

export async function updatePipelineTemplate(
  id: string,
  body: PipelineTemplateUpdate,
): Promise<PipelineTemplateView | Failure> {
  const response = await write('PUT', templatePath(id), body);
  return readOrFail<PipelineTemplateView | Failure>(response);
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
  return readOrFail<PipelineRunAccepted | Failure>(response);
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
  return readOrFail<Page<PipelineTemplateShareView> | Failure>(response);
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
  return readOrFail<PipelineTemplateShareView | Failure>(response);
}

export async function approvePipelineTemplateShare(
  shareId: string,
): Promise<PipelineTemplateShareView | Failure> {
  const response = await post(
    `/api/v1/pipeline-template-shares/${shareId}/approve` as ApiCallPath,
    {},
  );
  return readOrFail<PipelineTemplateShareView | Failure>(response);
}

export async function revokePipelineTemplateShare(
  shareId: string,
): Promise<PipelineTemplateShareView | Failure> {
  const response = await post(
    `/api/v1/pipeline-template-shares/${shareId}/revoke` as ApiCallPath,
    {},
  );
  return readOrFail<PipelineTemplateShareView | Failure>(response);
}

export async function savePipelineAsTemplate(
  definitionId: string,
  name: string,
  description?: string,
): Promise<PipelineRunAccepted | Failure> {
  const response = await post(`${definitionPath(definitionId)}/templates`, { name, description });
  return readOrFail<PipelineRunAccepted | Failure>(response);
}
