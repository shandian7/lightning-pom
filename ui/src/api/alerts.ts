// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/** The alert console's client: rules, channels, the transition log and the delivery queue. */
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
  withQuery,
} from './core';
import { checkRecord, requestBody, type RequestBody } from './contract';
import type { ApiCallPath } from './routes';

export interface AlertRuleParams {
  staleMinutes?: number;
  stalledMinutes?: number;
  windowMinutes?: number;
  failures?: number;
  cpuPercent?: number;
  memoryPercent?: number;
  diskPercent?: number;
  load1?: number;
}

export interface AlertRuleView {
  id: string;
  name: string;
  type: string;
  severity: string;
  enabled: boolean;
  params: AlertRuleParams;
  repeatMinutes: number;
  resolveAfterClean: number;
  notifyOnResolve: boolean;
  silentUntilEpochMillis: number | null;
  ownerUserIds: string[];
  channelIds: string[];
  createdBy: string;
  createdAtEpochMillis: number;
  updatedBy: string;
  updatedAtEpochMillis: number;
}

export interface AlertChannelView {
  id: string;
  name: string;
  kind: 'EMAIL' | 'WEBHOOK';
  provider: 'GENERIC' | 'DINGTALK' | 'WECOM' | 'FEISHU' | null;
  endpointHint: string;
  enabled: boolean;
  createdBy: string;
  createdAtEpochMillis: number;
  updatedBy: string;
  updatedAtEpochMillis: number;
}

export interface AlertEventView {
  id: string;
  tenant: string;
  ruleId: string;
  targetKey: string;
  state: 'FIRING' | 'RESOLVED';
  value: string;
  threshold: string;
  dataUntrusted: boolean;
  evaluatedAtEpochMillis: number;
  evaluatorInstance: string;
}

export interface AlertDeliveryView {
  id: string;
  tenant: string;
  eventId: string | null;
  channelId: string;
  kind: 'ALERT' | 'TEST';
  status: 'PENDING' | 'SENT' | 'DEAD';
  attempts: number;
  resendCount: number;
  nextAttemptAtEpochMillis: number;
  lastAttemptAtEpochMillis: number | null;
  lastError: string | null;
  createdAtEpochMillis: number;
}

/** The aggregate the front page reads instead of two 200-row pages. */
export interface AlertSummary {
  rules: {
    total: number;
    enabled: number;
    bySeverity: { CRITICAL: number; WARNING: number; INFO: number };
  };
  deliveries: {
    total: number;
    byStatus: { PENDING: number; SENT: number; DEAD: number };
  };
}

export interface PageOf<T> {
  records: T[];
  total: number;
  size: number;
  current: number;
  pages: number;
}

type RecordName = Parameters<typeof checkRecord>[0];

async function page<T>(path: ApiCallPath, record: RecordName | null): Promise<PageOf<T> | Failure> {
  const response = await call(path);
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
  const body = parsed as PageOf<T>;
  return {
    ...body,
    records:
      record === null ? body.records : body.records.map((row) => checkRecord<T>(record, row)),
  };
}

export async function listAlertRules(
  current = 1,
  size = 20,
): Promise<PageOf<AlertRuleView> | Failure> {
  return page<AlertRuleView>(`/api/v1/alert-rules?current=${current}&size=${size}`, 'RuleView');
}

/**
 * The front page's counts. One call replaces the two 200-row reads it used to make; the server fills every
 * bucket, so a zero here means zero and not "the list stopped at its limit".
 */
export async function readAlertSummary(): Promise<AlertSummary | Failure> {
  const response = await call('/api/v1/alerts/summary');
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
  return checkRecord<AlertSummary>('AlertSummaryView', parsed);
}

export async function createAlertRule(
  body: RequestBody<'RuleBody'>,
): Promise<AlertRuleView | Failure> {
  const response = await post('/api/v1/alert-rules', requestBody('RuleBody', body));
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
  return checkRecord<AlertRuleView>('RuleView', parsed);
}

export async function updateAlertRule(
  id: string,
  body: RequestBody<'RuleBody'>,
): Promise<AlertRuleView | Failure> {
  const response = await write('PUT', `/api/v1/alert-rules/${id}`, requestBody('RuleBody', body));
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
  return checkRecord<AlertRuleView>('RuleView', parsed);
}

export async function deleteAlertRule(id: string): Promise<true | Failure> {
  return noContent(await write('DELETE', `/api/v1/alert-rules/${id}`));
}

export async function silenceAlertRule(
  id: string,
  silentUntilEpochMillis: number | null,
): Promise<AlertRuleView | Failure> {
  const response = await post(
    `/api/v1/alert-rules/${id}/silence`,
    requestBody('SilenceBody', { silentUntilEpochMillis }),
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
  return checkRecord<AlertRuleView>('RuleView', parsed);
}

export async function previewAlertRule(
  id: string,
): Promise<
  | { ruleId: string; evaluatedAtEpochMillis: number; complete: boolean; candidates: unknown[] }
  | Failure
> {
  const response = await post(`/api/v1/alert-rules/${id}/preview`, {});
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
  return body as {
    ruleId: string;
    evaluatedAtEpochMillis: number;
    complete: boolean;
    candidates: unknown[];
  };
}

export async function listAlertChannels(
  current = 1,
  size = 20,
  query?: string,
): Promise<PageOf<AlertChannelView> | Failure> {
  const base = `/api/v1/alert-channels?current=${current}&size=${size}` as ApiCallPath;
  return page<AlertChannelView>(withQuery(base, query), 'ChannelView');
}

export async function createAlertChannel(
  body: RequestBody<'ChannelBody'>,
): Promise<AlertChannelView | Failure> {
  const response = await post('/api/v1/alert-channels', requestBody('ChannelBody', body));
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
  return checkRecord<AlertChannelView>('ChannelView', parsed);
}

export async function updateAlertChannel(
  id: string,
  body: RequestBody<'ChannelBody'>,
): Promise<AlertChannelView | Failure> {
  const response = await write(
    'PUT',
    `/api/v1/alert-channels/${id}`,
    requestBody('ChannelBody', body),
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
  return checkRecord<AlertChannelView>('ChannelView', parsed);
}

export async function deleteAlertChannel(id: string): Promise<true | Failure> {
  return noContent(await write('DELETE', `/api/v1/alert-channels/${id}`));
}

export async function testAlertChannel(
  id: string,
): Promise<{ sent: boolean; detail: string } | Failure> {
  const response = await post(`/api/v1/alert-channels/${id}/test`, {});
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
  return body as { sent: boolean; detail: string };
}

export async function listAlertEvents(
  ruleId: string | null,
  current = 1,
  size = 20,
): Promise<PageOf<AlertEventView> | Failure> {
  const filter = ruleId === null ? '' : `&ruleId=${encodeURIComponent(ruleId)}`;
  return page<AlertEventView>(
    `/api/v1/alert-events?current=${current}&size=${size}${filter}`,
    null,
  );
}

export async function listAlertDeliveries(
  current = 1,
  size = 20,
): Promise<PageOf<AlertDeliveryView> | Failure> {
  return page<AlertDeliveryView>(`/api/v1/alert-deliveries?current=${current}&size=${size}`, null);
}

export async function resendAlertDelivery(id: string): Promise<AlertDeliveryView | Failure> {
  const response = await post(`/api/v1/alert-deliveries/${id}/resend`, {});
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
  return body as AlertDeliveryView;
}
