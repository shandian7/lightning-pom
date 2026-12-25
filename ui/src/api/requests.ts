// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * Shared buffered request helpers: a JSON read, a JSON write, the truncated row list and the attachment
 * download. They all keep the same failure classification every screen already handles.
 */

import { checkRecord } from './contract';
import { answered, call, classify, isFailure, jsonOrFail, write, type Failure } from './core';
import type { ApiCallPath } from './routes';

export async function readJson<T>(path: ApiCallPath): Promise<T | Failure> {
  const response = await call(path);
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  return isFailure(body) ? body : (body as T);
}

export async function writeJson<T>(
  method: 'POST' | 'PUT',
  path: ApiCallPath,
  payload?: unknown,
  timeoutMillis?: number,
): Promise<T | Failure> {
  const response =
    timeoutMillis === undefined
      ? await write(method, path, payload)
      : await write(method, path, payload, { timeoutMillis });
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  if (response.status === 204) {
    return undefined as T;
  }
  const body = await jsonOrFail(response);
  return isFailure(body) ? body : (body as T);
}

export async function listRows<T>(
  path: ApiCallPath,
  record: Parameters<typeof checkRecord>[0],
): Promise<{ rows: T[]; truncated: boolean } | Failure> {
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
  const rows = parsed as T[];
  // The truncation fact travels in a header on purpose (the body keeps the array shape every client
  // already reads); a list that silently stopped early would be a lie the operator cannot see.
  const truncated = response.headers.get('X-LightningPom-Truncated') === 'true';
  return { rows: rows.map((row) => checkRecord<T>(record, row)), truncated };
}

/** Bytes, not JSON: the caller turns them into a download and may compare the digest with the header. */
export async function downloadFile(
  path: ApiCallPath,
  sourcePath: string,
): Promise<{ blob: Blob; filename: string; sha256: string | null } | Failure> {
  const response = await call(path, undefined, { timeoutMillis: 0 });
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const disposition = response.headers.get('Content-Disposition') ?? '';
  const named = /filename="([^"]+)"/.exec(disposition);
  const fallback =
    sourcePath
      .split('/')
      .filter((part) => part.length > 0)
      .pop() ?? 'download';
  return {
    blob: await response.blob(),
    filename: named?.[1] ?? fallback,
    sha256: response.headers.get('X-File-Sha256'),
  };
}
