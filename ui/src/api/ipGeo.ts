// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * The platform-wide IP geo dataset: its status and the two ways an administrator maintains it (manual
 * import of a dataset text, refresh from the configured update URL).
 */

import { answered, call, classify, isFailure, jsonOrFail, post, type Failure } from './core';

export interface IpGeoStatusView {
  source: 'MANUAL' | 'REMOTE' | string | null;
  fileName: string | null;
  rowCount: number;
  sizeBytes: number;
  revision: string | null;
  updatedBy: string | null;
  updatedAtEpochMillis: number | null;
  autoUpdateConfigured: boolean;
  autoUpdateUrl: string;
}

async function readStatus(response: Response): Promise<IpGeoStatusView | Failure> {
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return body as IpGeoStatusView;
}

export async function readIpGeo(): Promise<IpGeoStatusView | Failure> {
  const response = await call('/api/v1/ip-geo');
  if (isFailure(response)) {
    return response;
  }
  return readStatus(response);
}

export async function importIpGeo(
  fileName: string,
  content: string,
): Promise<IpGeoStatusView | Failure> {
  const response = await post('/api/v1/ip-geo/import', { fileName, content });
  if (isFailure(response)) {
    return response;
  }
  return readStatus(response);
}

export async function refreshIpGeo(): Promise<IpGeoStatusView | Failure> {
  const response = await post('/api/v1/ip-geo/update', {});
  if (isFailure(response)) {
    return response;
  }
  return readStatus(response);
}
