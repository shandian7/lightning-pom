// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * Tenant-wide environment variables.
 *
 * <p>Two facts shape this module. The list carries names and never values - a secret has no read path at all,
 * and a plaintext row is withheld because the page manages names rather than displaying configuration. And a
 * write is a PUT under the name: re-declaring one means the new value, so the answer says whether it replaced.
 */

import { checkRecord, requestBody } from './contract';
import {
  DEFAULT_PAGE_SIZE,
  answered,
  call,
  classify,
  isFailure,
  jsonOrFail,
  pageUrl,
  write,
  type Failure,
  type Page,
} from './core';

export interface TenantVariableView {
  key: string;
  secret: boolean;
  updatedAtEpochMillis: number;
  updatedBy: string;
  /** The readable name behind `updatedBy`; null when no account answers, so the id stays the handle. */
  updatedByName?: string | null;
}

export interface TenantVariableWrite {
  value: string;
  /** Omitted means plaintext: a caller that does not say stores what it typed. */
  secret?: boolean;
}

export interface TenantVariableDeleted {
  key: string;
  removed: boolean;
}

export async function listTenantVariables(
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<TenantVariableView> | Failure> {
  const response = await call(pageUrl('/api/v1/tenant-variables', current, size));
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
  const page = body as Page<TenantVariableView>;
  return {
    ...page,
    records: page.records.map((item) =>
      checkRecord<TenantVariableView>('TenantVariableView', item),
    ),
  };
}

export async function setTenantVariable(
  key: string,
  request: TenantVariableWrite,
): Promise<TenantVariableView | Failure> {
  const response = await write(
    'PUT',
    `/api/v1/tenant-variables/${encodeURIComponent(key)}`,
    requestBody('TenantVariableWrite', request),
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
  return checkRecord<TenantVariableView>('TenantVariableView', body);
}

export async function deleteTenantVariable(key: string): Promise<TenantVariableDeleted | Failure> {
  const response = await write('DELETE', `/api/v1/tenant-variables/${encodeURIComponent(key)}`);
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
  return body as TenantVariableDeleted;
}
