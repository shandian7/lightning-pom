/**
 * File transfers against one agent: the ledger, the multipart push, the byte pull and the cancel. The push and
 * the pull opt out of the read deadline because their bodies are allowed to take their time.
 */

import {
  DEFAULT_PAGE_SIZE,
  answered,
  call,
  classify,
  isFailure,
  jsonOrFail,
  pageUrl,
  takeCsrfKey,
  type Failure,
  type Page,
} from './core';
import type { ApiCallPath } from './routes';

/**
 * One ledger row. The path travels as a digest on purpose - the readable route lives in the audit record the
 * transferId points at. The three stamps answer different questions: openedAt is when it began, updatedAt is
 * when anybody last touched the row (a filed cancel moves it), progressAt is when the driver last said bytes
 * arrived, and only that last one says whether the transfer is actually moving.
 */
export interface TransferRow {
  transferId: string;
  direction: 'PUSH' | 'PULL';
  state: 'IN_FLIGHT' | 'COMPLETED' | 'FAILED' | 'CANCELLED';
  pathDigest: string;
  sizeBytes: number;
  bytesTransferred: number;
  sha256: string;
  openedAtEpochMillis: number;
  updatedAtEpochMillis: number;
  progressAtEpochMillis: number;
  detail: string;
}

export interface PushAnswer {
  transferId: string;
  sizeBytes: number;
  sha256: string;
}

export interface CancelTransferAnswer {
  transferId: string;
  outcome: string;
  detail: string;
}

export async function listTransfers(
  agentId: string,
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<TransferRow> | Failure> {
  const response = await call(
    pageUrl(`/api/v1/agents/${agentId}/transfers` as ApiCallPath, current, size),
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
  return body as Page<TransferRow>;
}

/** Multipart, and the browser sets the boundary: a Content-Type header here would overwrite it and break the part. */
export async function pushFile(
  agentId: string,
  file: File,
  rootId: string,
  path: string,
  replace: boolean,
): Promise<PushAnswer | Failure> {
  const key = await takeCsrfKey();
  if (isFailure(key)) {
    return key;
  }
  const form = new FormData();
  form.append('file', file);
  const query = `rootId=${encodeURIComponent(rootId)}&path=${encodeURIComponent(path)}&replace=${replace}`;
  const response = await call(
    `/api/v1/agents/${agentId}/files?${query}`,
    {
      method: 'POST',
      headers: { [key.headerName]: key.token },
      body: form,
    },
    { timeoutMillis: 0 },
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
  return body as PushAnswer;
}

/** Bytes, not JSON: the caller owns turning them into a download and into a digest it can compare with the ledger. */
export async function pullFile(
  agentId: string,
  rootId: string,
  path: string,
): Promise<{ blob: Blob; filename: string } | Failure> {
  const query = `rootId=${encodeURIComponent(rootId)}&path=${encodeURIComponent(path)}`;
  const response = await call(`/api/v1/agents/${agentId}/files/content?${query}`, undefined, {
    timeoutMillis: 0,
  });
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const disposition = response.headers.get('Content-Disposition') ?? '';
  const named = /filename="([^"]+)"/.exec(disposition);
  const fallback =
    path
      .split('/')
      .filter((part) => part.length > 0)
      .pop() ?? 'download';
  return { blob: await response.blob(), filename: named?.[1] ?? fallback };
}

/** 202, and the outcome says only that the peer was told: the terminal row is written by the driving thread. */
export async function cancelTransfer(
  agentId: string,
  transferId: string,
  reason: string,
): Promise<CancelTransferAnswer | Failure> {
  const key = await takeCsrfKey();
  if (isFailure(key)) {
    return key;
  }
  const query = reason.length > 0 ? `?reason=${encodeURIComponent(reason)}` : '';
  const response = await call(`/api/v1/agents/${agentId}/transfers/${transferId}${query}`, {
    method: 'DELETE',
    headers: { [key.headerName]: key.token },
  });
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
  return body as CancelTransferAnswer;
}
