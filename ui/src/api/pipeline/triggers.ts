// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { call, noContent, post, write, type Failure } from '../core';
import type { ApiCallPath } from '../routes';
import { definitionPath, readOrFail } from './codec';
import type { PipelineTriggerKind } from './types';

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
  return readOrFail<PipelineTriggerView[] | Failure>(response);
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
  return readOrFail<PipelineTriggerConfiguration | Failure>(response);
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
  return readOrFail<PipelineTriggerConfiguration | Failure>(response);
}

export async function rotatePipelineHookSecret(
  definitionId: string,
): Promise<PipelineTriggerConfiguration | Failure> {
  const response = await post(
    `${definitionPath(definitionId)}/triggers/hook/rotate-secret` as ApiCallPath,
    {},
  );
  return readOrFail<PipelineTriggerConfiguration | Failure>(response);
}

export async function deletePipelineHook(definitionId: string): Promise<true | Failure> {
  return noContent(
    await write('DELETE', `${definitionPath(definitionId)}/triggers/hook` as ApiCallPath),
  );
}
