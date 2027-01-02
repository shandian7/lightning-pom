// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/** Monitor items: their configuration, their check history and the notifications they produced. */

import {
  answered,
  call,
  classify,
  isFailure,
  jsonOrFail,
  noContent,
  post,
  write,
  type Failure,
} from './core';
import { requestBody, type RequestBody } from './contract';

export type MonitorKind = 'HTTP' | 'SSL' | 'PORT' | 'NODE_THRESHOLD' | 'SERVICE_STATUS';
export type MonitorStatusValue = 'UNKNOWN' | 'UP' | 'DOWN';

export interface MonitorItemSpecView {
  kind: MonitorKind;
  target: string;
  metric: string | null;
  threshold: number | null;
  intervalMinutes: number;
  repeatMinutes: number;
}

export interface MonitorStateView {
  status: MonitorStatusValue;
  lastCheckedAtEpochMillis: number | null;
  lastDetail: string | null;
  lastNotifiedAtEpochMillis: number | null;
  nextCheckAtEpochMillis: number;
}

export interface MonitorItemView {
  id: string;
  name: string;
  spec: MonitorItemSpecView;
  enabled: boolean;
  state: MonitorStateView;
  channelIds: string[];
  createdBy: string;
  createdAtEpochMillis: number;
  updatedBy: string;
  updatedAtEpochMillis: number;
}

export interface MonitorCheckView {
  id: string;
  checkedAtEpochMillis: number;
  status: 'UP' | 'DOWN';
  value: number | null;
  message: string | null;
  durationMillis: number;
}

export interface MonitorNotificationView {
  id: string;
  channelId: string;
  kind: 'DOWN' | 'RECOVERY';
  status: 'PENDING' | 'SENT' | 'DEAD';
  attempts: number;
  lastError: string | null;
  createdAtEpochMillis: number;
  sentAtEpochMillis: number | null;
}

async function records<T>(response: Response | Failure): Promise<T[] | Failure> {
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
  return (body as { records: T[] }).records;
}

export async function listMonitorItems(): Promise<MonitorItemView[] | Failure> {
  return records<MonitorItemView>(await call('/api/v1/monitor-items'));
}

export async function createMonitorItem(
  body: RequestBody<'MonitorItemBody'>,
): Promise<MonitorItemView | Failure> {
  const response = await post('/api/v1/monitor-items', requestBody('MonitorItemBody', body));
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const parsed = await jsonOrFail(response);
  if (isFailure(parsed)) {
    return parsed;
  }
  return parsed as MonitorItemView;
}

export async function updateMonitorItem(
  id: string,
  body: RequestBody<'MonitorItemBody'>,
): Promise<MonitorItemView | Failure> {
  const response = await write(
    'PUT',
    `/api/v1/monitor-items/${id}`,
    requestBody('MonitorItemBody', body),
  );
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const parsed = await jsonOrFail(response);
  if (isFailure(parsed)) {
    return parsed;
  }
  return parsed as MonitorItemView;
}

export async function deleteMonitorItem(id: string): Promise<true | Failure> {
  return noContent(await write('DELETE', `/api/v1/monitor-items/${id}`));
}

export async function listMonitorChecks(
  id: string,
  limit = 200,
): Promise<MonitorCheckView[] | Failure> {
  return records<MonitorCheckView>(await call(`/api/v1/monitor-items/${id}/checks?limit=${limit}`));
}

export async function listMonitorNotifications(
  id: string,
  limit = 50,
): Promise<MonitorNotificationView[] | Failure> {
  return records<MonitorNotificationView>(
    await call(`/api/v1/monitor-items/${id}/notifications?limit=${limit}`),
  );
}
