// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * The script library: the eighth screen.
 *
 * <p>The body is stored as written and expanded only at run time, so a read returns exactly the text an
 * operator reviewed. Nothing below has a field for a secret value: `secretRefs` maps a placeholder to an
 * asset id, and the control plane decrypts that credential for the one dispatch. A start answers 202 with
 * the run id; the run is polled with `after` until it reaches a terminal state.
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
  post,
  write,
  type Failure,
  type Page,
  withQuery,
} from './core';
import type { ApiCallPath } from './routes';
import type { CommandRun, CommandRunAccepted } from './runs';

export type ScriptKind = 'SHELL' | 'ARGV';

export interface ScriptView {
  id: string;
  name: string;
  description: string;
  body: string;
  kind: ScriptKind;
  defaultArgs: string;
  createdAtEpochMillis: number;
  createdBy: string;
  /** The readable name behind `createdBy`; null when no account answers, so the id stays the handle. */
  createdByName?: string | null;
  updatedAtEpochMillis: number;
  updatedBy: string;
  updatedByName?: string | null;
}

/**
 * A stored script also has a `kind`, and its SHELL/ARGV values are not FailureKind members but the shared
 * structural guard cannot know that. A real refusal always carries a operator-readable `message`; requiring
 * it keeps a successful ScriptView on the success branch at both the API boundary and its callers.
 */
export function isScriptFailure(answer: unknown): answer is Failure {
  return isFailure(answer) && 'message' in answer;
}

/** `kind` defaults to SHELL; an ARGV body is one argument per line. */
export interface ScriptWrite {
  name: string;
  description?: string;
  body: string;
  kind?: ScriptKind;
  defaultArgs?: string;
}

export type ScriptRunStatus = 'COMPLETED' | 'FAILED' | 'ABORTED' | 'TIMED_OUT';

/** `secretRefs` is placeholder name to asset id, and only password credentials are injectable. */
export interface ScriptRunRequest {
  agentId: string;
  variables?: Record<string, string>;
  secretRefs?: Record<string, string>;
  /** 1..600000; the control plane defaults to 60000 when omitted. */
  timeoutMillis?: number;
}

/** A script run is the same asynchronous shape as a command run; the full type lives in `runs.ts`. */
export type ScriptRunResult = CommandRun;

/** One history row; `commandId` is the handle the existing abort and instruction routes understand. */
export interface ScriptRunRow {
  id: string;
  agentId: string;
  commandId: string;
  actor: string;
  startedAtEpochMillis: number;
  exitCode: number | null;
  status: ScriptRunStatus;
}

export interface ScriptDeleteAnswer {
  id: string;
  deleted: boolean;
}

export async function listScripts(
  current = 1,
  size = DEFAULT_PAGE_SIZE,
  query?: string,
): Promise<Page<ScriptView> | Failure> {
  const response = await call(withQuery(pageUrl('/api/v1/scripts', current, size), query));
  if (isScriptFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const parsed = await jsonOrFail(response);
  if (isScriptFailure(parsed)) {
    return parsed;
  }
  const page = parsed as Page<ScriptView>;
  return {
    ...page,
    records: page.records.map((item) => checkRecord<ScriptView>('ScriptView', item)),
  };
}

/**
 * One script by id. The list is the roster; this is the read a deep link (`#/scripts/<id>/...`) uses, so a
 * hand-over link does not have to scan the library first.
 */
export async function readScript(id: string): Promise<ScriptView | Failure> {
  const response = await call(`/api/v1/scripts/${id}` as ApiCallPath);
  if (isScriptFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isScriptFailure(body)) {
    return body;
  }
  return checkRecord<ScriptView>('ScriptView', body);
}

export async function createScript(request: ScriptWrite): Promise<ScriptView | Failure> {
  const response = await post('/api/v1/scripts', requestBody('ScriptRequest', request));
  if (isScriptFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isScriptFailure(body)) {
    return body;
  }
  return checkRecord<ScriptView>('ScriptView', body);
}

/**
 * The `expectedUpdatedAtEpochMillis` is the snapshot the operator read, not the current clock: the control plane
 * refuses a write that landed after that reading, which is what keeps two editors from silently
 * overwriting each other.
 */
export async function updateScript(
  id: string,
  request: ScriptWrite & { expectedUpdatedAtEpochMillis: number },
): Promise<ScriptView | Failure> {
  const response = await write(
    'PUT',
    `/api/v1/scripts/${id}`,
    requestBody('ScriptUpdateRequest', request),
  );
  if (isScriptFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isScriptFailure(body)) {
    return body;
  }
  return checkRecord<ScriptView>('ScriptView', body);
}

export async function deleteScript(id: string): Promise<ScriptDeleteAnswer | Failure> {
  const response = await write('DELETE', `/api/v1/scripts/${id}`);
  if (isScriptFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isScriptFailure(body)) {
    return body;
  }
  return body as ScriptDeleteAnswer;
}

export async function runScript(
  id: string,
  request: ScriptRunRequest,
): Promise<CommandRunAccepted | Failure> {
  // The start returns 202 with the run id; the request no longer holds the dispatch open.
  const response = await post(
    `/api/v1/scripts/${id}/run`,
    requestBody('ScriptRunRequest', request),
    { timeoutMillis: 0 },
  );
  if (isScriptFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isScriptFailure(body)) {
    return body;
  }
  return body as CommandRunAccepted;
}

/** One poll of a script run. `after` is the last event sequence the caller has seen. */
export async function getScriptRun(
  id: string,
  runId: string,
  after = 0,
): Promise<CommandRun | Failure> {
  const response = await call(`/api/v1/scripts/${id}/runs/${runId}?after=${after}&limit=100`);
  if (isScriptFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isScriptFailure(body)) {
    return body;
  }
  return body as CommandRun;
}

export async function listScriptRuns(
  id: string,
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<ScriptRunRow> | Failure> {
  const response = await call(pageUrl(`/api/v1/scripts/${id}/runs` as ApiCallPath, current, size));
  if (isScriptFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isScriptFailure(body)) {
    return body;
  }
  return body as Page<ScriptRunRow>;
}

/**
 * A public door into one script. The row carries the token's prefix, never the token; the plaintext
 * exists only in the answer to the create call, which is why `ScriptTriggerCreated` is a separate type and
 * `ScriptTriggerView` has no field for it.
 */
export type ScriptTriggerState = 'ACTIVE' | 'REVOKED' | 'EXPIRED';

export interface ScriptTriggerView {
  id: string;
  name: string;
  tokenPrefix: string;
  agentId: string;
  variables: number;
  minIntervalSeconds: number;
  expiresAtEpochMillis: number | null;
  revokedAtEpochMillis: number | null;
  lastUsedAtEpochMillis: number | null;
  createdAtEpochMillis: number;
  createdBy: string;
  state: ScriptTriggerState;
}

/** The target and the parameters are fixed here: the public route accepts a token and nothing else. */
export interface ScriptTriggerWrite {
  name: string;
  agentId: string;
  variables?: Record<string, string>;
  minIntervalSeconds?: number;
  expiresAtEpochMillis?: number;
}

/** The one answer that carries the plaintext. Show it once; the row cannot reproduce it. */
export interface ScriptTriggerCreated {
  trigger: ScriptTriggerView;
  token: string;
}

export interface ScriptTriggerRevoked {
  id: string;
  revoked: boolean;
}

export async function listScriptTriggers(
  id: string,
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<ScriptTriggerView> | Failure> {
  const response = await call(
    pageUrl(`/api/v1/scripts/${id}/triggers` as ApiCallPath, current, size),
  );
  if (isScriptFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isScriptFailure(body)) {
    return body;
  }
  return body as Page<ScriptTriggerView>;
}

export async function createScriptTrigger(
  id: string,
  request: ScriptTriggerWrite,
): Promise<ScriptTriggerCreated | Failure> {
  const response = await post(
    `/api/v1/scripts/${id}/triggers`,
    requestBody('ScriptTriggerRequest', request),
  );
  if (isScriptFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isScriptFailure(body)) {
    return body;
  }
  return body as ScriptTriggerCreated;
}

export async function revokeScriptTrigger(
  id: string,
  triggerId: string,
): Promise<ScriptTriggerRevoked | Failure> {
  const response = await write('DELETE', `/api/v1/scripts/${id}/triggers/${triggerId}`);
  if (isScriptFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isScriptFailure(body)) {
    return body;
  }
  return body as ScriptTriggerRevoked;
}
