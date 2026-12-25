// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { checkRecord, requestBody } from './contract';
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
} from './core';
import type { ApiCallPath } from './routes';

export type ServiceRunMode = 'JAR' | 'FILE' | 'SCRIPT';
export type ServiceRestartPolicy = 'ON_FAILURE' | 'ALWAYS' | 'NEVER';
export type ServiceActualState = 'STARTING' | 'RUNNING' | 'STOPPING' | 'STOPPED' | 'FAILED';
export type ServiceProbeKind = 'NONE' | 'TCP' | 'HTTP';
export type ServiceHealth = 'UNKNOWN' | 'HEALTHY' | 'UNHEALTHY';

export interface ServiceRuntimeView {
  desiredState: 'RUNNING' | 'STOPPED';
  actualState: ServiceActualState;
  pid: number | null;
  exitCode: number | null;
  restartCount: number;
  lastError: string | null;
  reportedAtEpochMillis: number | null;
  definitionVersion: number;
  health: ServiceHealth;
  probeError: string | null;
}

/**
 * A resident (constant) service. Named apart from the Swarm `ServiceView` on purpose: the generated
 * contract uses `ServiceView` for a Swarm service and `ConstantServiceView` for this one, and sharing
 * one name made the two records interchangeable at compile time.
 */
export interface ConstantServiceView {
  id: string;
  agentId: string;
  name: string;
  runMode: ServiceRunMode;
  mainClass: string | null;
  jvmArgs: string | null;
  args: string | null;
  command: string | null;
  scriptId: string | null;
  workingDirectory: string;
  hasEnvironment: boolean;
  restartPolicy: ServiceRestartPolicy;
  autoStart: boolean;
  logMaxBytes: number;
  logKeepFiles: number;
  probeKind: ServiceProbeKind;
  probePort: number | null;
  probePath: string | null;
  probeIntervalSeconds: number;
  probeFailureThreshold: number;
  version: number;
  createdBy: string;
  createdAtEpochMillis: number;
  updatedBy: string;
  updatedAtEpochMillis: number;
  runtime: ServiceRuntimeView | null;
}

/** The write body; the environment is plaintext only here and never returned by a read. */
export interface ServiceWrite {
  agentId: string;
  name: string;
  runMode: ServiceRunMode;
  mainClass?: string;
  jvmArgs?: string;
  args?: string;
  command?: string;
  scriptId?: string;
  workingDirectory: string;
  environment?: Record<string, string>;
  restartPolicy?: ServiceRestartPolicy;
  autoStart?: boolean;
  logMaxBytes?: number;
  logKeepFiles?: number;
  probeKind?: ServiceProbeKind;
  probePort?: number;
  probePath?: string;
  probeIntervalSeconds?: number;
  probeFailureThreshold?: number;
}

export interface ServiceLogView {
  serviceId: string;
  text: string;
  truncated: boolean;
  lines: number;
}

export async function listServices(
  current = 1,
  size = 200,
): Promise<Page<ConstantServiceView> | Failure> {
  const response = await call(pageUrl('/api/v1/services', current, size));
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
  const page = body as Page<ConstantServiceView>;
  return {
    ...page,
    records: page.records.map((item) =>
      checkRecord<ConstantServiceView>('ConstantServiceView', item),
    ),
  };
}

export async function createService(request: ServiceWrite): Promise<ConstantServiceView | Failure> {
  const response = await post(
    '/api/v1/services',
    requestBody('ServiceBody', request as unknown as Record<string, unknown>),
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
  return checkRecord<ConstantServiceView>('ConstantServiceView', body);
}

export async function updateService(
  id: string,
  request: ServiceWrite,
): Promise<ConstantServiceView | Failure> {
  const response = await write(
    'PUT',
    `/api/v1/services/${id}`,
    requestBody('ServiceBody', request as unknown as Record<string, unknown>),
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
  return checkRecord<ConstantServiceView>('ConstantServiceView', body);
}

export async function deleteService(id: string, confirmName: string): Promise<true | Failure> {
  return noContent(
    await write(
      'DELETE',
      `/api/v1/services/${id}?confirmName=${encodeURIComponent(confirmName)}` as ApiCallPath,
    ),
  );
}

export async function startService(id: string): Promise<true | Failure> {
  return noContent(await post(`/api/v1/services/${id}/start`, {}));
}

export async function stopService(id: string): Promise<true | Failure> {
  return noContent(await post(`/api/v1/services/${id}/stop`, {}));
}

export async function restartService(id: string): Promise<true | Failure> {
  return noContent(await post(`/api/v1/services/${id}/restart`, {}));
}

export async function readServiceLogs(id: string, tail = 200): Promise<ServiceLogView | Failure> {
  const response = await call(`/api/v1/services/${id}/logs?tail=${tail}` as ApiCallPath);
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
  return body as ServiceLogView;
}

export async function clearServiceLogs(id: string, confirmName: string): Promise<true | Failure> {
  return noContent(
    await write(
      'DELETE',
      `/api/v1/services/${id}/logs?confirmName=${encodeURIComponent(confirmName)}` as ApiCallPath,
    ),
  );
}

export { DEFAULT_PAGE_SIZE };
