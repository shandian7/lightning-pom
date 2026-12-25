// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * The batch command backend's operator surface. One script template fanned out to a bounded
 * set of machines; every target keeps its own run row, so the batch reads as a list of per-target states
 * rather than one opaque job.
 *
 * <p>`BatchView` is declared in the service, not in a controller, so the contract generator's record scan
 * does not see it and this module cannot call `checkRecord` for it. The fields below mirror the record
 * one-for-one; that mirror is the only thing keeping a renamed component honest, which is recorded as a
 * boundary rather than silently assumed.
 */

import {
  answered,
  call,
  classify,
  DEFAULT_PAGE_SIZE,
  isFailure,
  jsonOrFail,
  pageUrl,
  post,
  type Failure,
  type Page,
} from './core';
import type { ApiCallPath } from './routes';
import { requestBody } from './contract';

/** The batch-level state, derived from the targets; `QUEUED` is not a batch state, it is a target's. */
export type CommandBatchStatus = 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'PARTIAL' | 'CANCELLED';

/** One target's reading: `CANCELLED` means it never left the queue because the batch was cancelled. */
export type CommandBatchTargetState =
  'QUEUED' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'ABORTED' | 'TIMED_OUT' | 'CANCELLED' | 'LOST';

export interface CommandBatchTarget {
  agentId: string;
  runId: string | null;
  state: CommandBatchTargetState;
  error: string | null;
}

export interface CommandBatchView {
  id: string;
  scriptId: string;
  requestedBy: string;
  status: CommandBatchStatus;
  targetCount: number;
  concurrency: number;
  timeoutMillis: number;
  cancelRequested: boolean;
  createdAtEpochMillis: number;
  variableCount: number;
  secretCount: number;
  targets: CommandBatchTarget[];
}

/** `concurrency` is 1..10; recorded now, genuinely throttled once the A1 dispatcher lands. */
export interface CommandBatchDispatch {
  scriptId: string;
  agentIds: string[];
  concurrency: number;
  timeoutMillis: number;
  variables?: Record<string, string>;
  secretRefs?: Record<string, string>;
}

export interface CommandBatchAccepted {
  id: string;
}

function readView(value: unknown): CommandBatchView {
  return value as CommandBatchView;
}

export async function dispatchCommandBatch(
  request: CommandBatchDispatch,
): Promise<CommandBatchAccepted | Failure> {
  // The fan-out is synchronous on the control plane for up to the timeout, so the start opts out of the
  // default deadline the way a single dispatch does.
  const response = await post('/api/v1/command-batches', requestBody('BatchRequest', request), {
    timeoutMillis: 0,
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
  return body as CommandBatchAccepted;
}

export async function listCommandBatches(
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<CommandBatchView> | Failure> {
  const response = await call(pageUrl('/api/v1/command-batches', current, size));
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
  const page = body as Page<CommandBatchView>;
  return { ...page, records: page.records.map(readView) };
}

export async function getCommandBatch(id: string): Promise<CommandBatchView | null | Failure> {
  const response = await call(`/api/v1/command-batches/${id}` satisfies ApiCallPath);
  if (isFailure(response)) {
    return response;
  }
  if (response.status === 404) {
    return null;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return readView(body);
}

export async function cancelCommandBatch(id: string): Promise<CommandBatchView | null | Failure> {
  const response = await post(
    `/api/v1/command-batches/${id}/cancel` satisfies ApiCallPath,
    undefined,
    {
      timeoutMillis: 0,
    },
  );
  if (isFailure(response)) {
    return response;
  }
  if (response.status === 404) {
    return null;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return readView(body);
}
