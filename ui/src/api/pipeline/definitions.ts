// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { requestBody } from '../contract';
import {
  DEFAULT_PAGE_SIZE,
  call,
  isFailure,
  noContent,
  post,
  takeCsrfKey,
  write,
  type Failure,
  type Page,
} from '../core';
import type { ApiCallPath } from '../routes';
import { definitionPath, readOrFail } from './codec';
import type {
  PipelineRevisionView,
  PipelineSimulationRequest,
  PipelineSimulationView,
} from './runs';
import type {
  PipelineDefinitionDraft,
  PipelineDefinitionSummaryView,
  PipelineDefinitionView,
  PipelineRunAccepted,
  PipelineValidationResult,
  PipelineWrite,
} from './types';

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
  return readOrFail<Page<PipelineDefinitionSummaryView> | Failure>(response);
}

export async function getPipeline(id: string): Promise<PipelineDefinitionView | Failure> {
  const response = await call(definitionPath(id));
  return readOrFail<PipelineDefinitionView | Failure>(response);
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
  return readOrFail<Page<PipelineRevisionView> | Failure>(response);
}

export async function getPipelineRevision(
  id: string,
  version: number,
): Promise<PipelineRevisionView | Failure> {
  const response = await call(`${definitionPath(id)}/revisions/${version}`);
  return readOrFail<PipelineRevisionView | Failure>(response);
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
  return readOrFail<PipelineDefinitionView | Failure>(response);
}

export async function simulatePipeline(
  id: string,
  body: PipelineSimulationRequest = {},
): Promise<PipelineSimulationView | Failure> {
  const response = await post(
    `${definitionPath(id)}/simulate`,
    requestBody('SimulatePipeline', body),
  );
  return readOrFail<PipelineSimulationView | Failure>(response);
}

export async function createPipeline(
  body: PipelineWrite,
): Promise<PipelineDefinitionView | Failure> {
  const response = await write('POST', '/api/v1/pipelines', requestBody('SavePipeline', body));
  return readOrFail<PipelineDefinitionView | Failure>(response);
}

export async function updatePipeline(
  id: string,
  body: PipelineWrite,
): Promise<PipelineDefinitionView | Failure> {
  const response = await write('PUT', definitionPath(id), requestBody('SavePipeline', body));
  return readOrFail<PipelineDefinitionView | Failure>(response);
}

export async function validatePipeline(
  id: string,
  body: PipelineWrite,
): Promise<PipelineValidationResult | Failure> {
  const response = await post(
    `${definitionPath(id)}/validate` as ApiCallPath,
    requestBody('SavePipeline', body),
  );
  return readOrFail<PipelineValidationResult | Failure>(response);
}

export async function upgradePipelineFormat(
  id: string,
  toVersion: 2,
): Promise<PipelineDefinitionDraft | Failure> {
  const response = await post(
    `${definitionPath(id)}/upgrade-format` as ApiCallPath,
    requestBody('UpgradePipelineFormat', { toVersion }),
  );
  return readOrFail<PipelineDefinitionDraft | Failure>(response);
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
  return readOrFail<PipelineDefinitionView | Failure>(response);
}

export async function copyPipeline(
  id: string,
  name: string,
): Promise<PipelineDefinitionView | Failure> {
  const response = await post(`${definitionPath(id)}/copy`, requestBody('CopyPipeline', { name }));
  return readOrFail<PipelineDefinitionView | Failure>(response);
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
  return readOrFail<PipelineRunAccepted | Failure>(response);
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
  return readOrFail<PipelineExportFile>(response, async (ok) => {
    const disposition = ok.headers.get('Content-Disposition') ?? '';
    const filename = /filename="?([^";]+)"?/.exec(disposition)?.[1] ?? `${id}.${format}`;
    return { blob: await ok.blob(), filename };
  });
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
  return readOrFail<PipelineDefinitionView | Failure>(response);
}
