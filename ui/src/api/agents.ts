// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * The fleet: the machines in this tenant, the command mirror and dispatch, the enrollment codes that put a
 * machine on it, and the revocation that ends one. The command routes are synchronous by contract, so the
 * dispatch call opts out of the read deadline and owns its waiting state.
 */

import { checkRecord, requestBody } from './contract';
import type { CommandRun, CommandRunAccepted } from './runs';
import {
  DEFAULT_PAGE_SIZE,
  answered,
  call,
  classify,
  isFailure,
  jsonOrFail,
  pageUrl,
  post,
  takeCsrfKey,
  type Failure,
  type Page,
  withQuery,
} from './core';

/**
 * A machine in this tenant. `revokedAt` is not a deletion - the row stays, which is what lets the audit chain
 * keep naming the machine it describes. `lastSeenAt` is the heartbeat's own last write, so its freshness is one
 * heartbeat period, as the contract says. `publicKeyFingerprint` is the `SHA-256:` digest the control plane
 * answers instead of the key itself: the key is the machine's identity, and the console never needs the whole
 * value - comparing a fingerprint out of band is what an operator does with it.
 */
export interface Agent {
  id: string;
  name: string;
  publicKeyFingerprint: string;
  agentVersion: string | null;
  enrolledAtEpochMillis: number;
  lastSeenAtEpochMillis: number | null;
  revokedAtEpochMillis: number | null;
  /** False only when the deployment pins an expected agent build and this machine reports another. */
  versionMatches?: boolean;
}

export interface RunningCommand {
  commandId: string;
  agentId: string;
  firstReportedAtEpochMillis: number;
  reportedAtEpochMillis: number;
}

/** The mirror's read with the server's own observation instant. An empty `commands` array is not "idle":
 * it is one heartbeat behind at most, and `observedAt` is the anchor that says how old that may be.
 * `runningCommandsAdvertised` separates the two reasons an empty list can have - the machine promised a
 * report and has nothing running, or it never promised one - and it is persisted, so an instance that does
 * not hold the socket can still answer it. */
export interface RunningCommandsPage {
  observedAtEpochMillis: number;
  heartbeatIntervalMillis: number;
  runningCommandsAdvertised: boolean;
  commands: RunningCommand[];
}

/** No output text: the contract answers with digests and byte counts. The full run shape lives in `runs.ts`. */
export interface AbortAnswer {
  commandId: string;
  outcome: 'aborting' | 'recorded';
  detail: string;
}

export async function listAgents(
  current = 1,
  size = DEFAULT_PAGE_SIZE,
  query?: string,
): Promise<Page<Agent> | Failure> {
  const response = await call(withQuery(pageUrl('/api/v1/agents', current, size), query));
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
  const page = parsed as Page<Agent>;
  return {
    ...page,
    records: page.records.map((item) => checkRecord<Agent>('AgentView', item)),
  };
}

/**
 * The contract has no single-agent read, so a deep link (`#/agents/<id>/...`) walks the roster pages until
 * it finds the id. The walk is bounded: a stale link should end in a sentence, not scan a huge fleet forever.
 */
export async function readAgent(agentId: string): Promise<Agent | Failure> {
  const size = 100;
  const maxPages = 20;
  let current = 1;
  for (;;) {
    const page = await listAgents(current, size);
    if (isFailure(page)) {
      return page;
    }
    const found = page.records.find((agent) => agent.id === agentId);
    if (found !== undefined) {
      return found;
    }
    if (current >= page.pages || current >= maxPages) {
      return {
        kind: 'unknown',
        code: 'NOT_FOUND',
        // detail leads in the alert, so the conclusion comes first and the longer explanation second.
        message: { key: 'agents.detail.notFoundBody' },
        detail: { key: 'agents.detail.notFound' },
      };
    }
    current += 1;
  }
}

export async function listRunningCommands(agentId: string): Promise<RunningCommandsPage | Failure> {
  const response = await call(`/api/v1/agents/${encodeURIComponent(agentId)}/commands?limit=50`);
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
  return body as RunningCommandsPage;
}

/**
 * Starts a command and returns 202 with the run id. The request no longer stays open: poll
 * `getCommandRun` with the last event sequence as `after`.
 */
export async function dispatchCommand(
  agentId: string,
  request: {
    argv: string[];
    rootId?: string;
    relativePath?: string;
    pathPrepend?: string[];
    timeoutMillis: number;
    environment?: Record<string, string>;
  },
): Promise<CommandRunAccepted | Failure> {
  const response = await post(
    `/api/v1/agents/${encodeURIComponent(agentId)}/commands`,
    requestBody('CommandRequest', request),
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
  return body as CommandRunAccepted;
}

/** One poll of a command run. `after` is the last event sequence the caller has seen. */
export async function getCommandRun(
  agentId: string,
  runId: string,
  after = 0,
): Promise<CommandRun | Failure> {
  const response = await call(
    `/api/v1/agents/${encodeURIComponent(agentId)}/commands/runs/${runId}?after=${after}&limit=100`,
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
  return body as CommandRun;
}

/** 202 with two outcomes, and the difference is the answer's, not ours to infer: `aborting` means this
 * instance holds the session and sent the frame, `recorded` means an instruction was filed for whoever does. */
export async function abortCommand(
  agentId: string,
  commandId: string,
  reason: string,
): Promise<AbortAnswer | Failure> {
  const key = await takeCsrfKey();
  if (isFailure(key)) {
    return key;
  }
  const query = reason.length > 0 ? `?reason=${encodeURIComponent(reason)}` : '';
  const response = await call(
    `/api/v1/agents/${encodeURIComponent(agentId)}/commands/${commandId}/abort${query}`,
    {
      method: 'POST',
      headers: { [key.headerName]: key.token },
    },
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
  return body as AbortAnswer;
}

/** What became of a filed stop instruction. `DELIVERED` means a driver sent the frame - not that the command
 * stopped, and not that the machine answered. `EXPIRED` means nobody delivered it inside the window.
 * `ABSENT` is a command with no row: never filed, or filed so long ago its trace was collected. Terminal rows
 * are kept for the same one-day window, so the distinction survives long enough to be asked about. */
export type FiledInstructionState = 'PENDING' | 'DELIVERED' | 'EXPIRED' | 'ABSENT';

export interface FiledInstruction {
  commandId: string;
  state: FiledInstructionState;
  requestedAtEpochMillis: number | null;
  expiresAtEpochMillis: number | null;
  /** When the row entered its current state: the delivery time for DELIVERED, the expiry time for EXPIRED. */
  stateAtEpochMillis: number | null;
}

export async function readFiledInstruction(
  agentId: string,
  commandId: string,
): Promise<FiledInstruction | Failure> {
  const response = await call(
    `/api/v1/agents/${encodeURIComponent(agentId)}/commands/${commandId}/instruction`,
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
  return body as FiledInstruction;
}

/**
 * The secret in this answer exists exactly once: the store keeps a digest, so no later read can hand it back.
 * The caller therefore owns showing it and owns losing it - which is why the screen keeps it in component
 * state and never in storage.
 */
export interface CreatedEnrollmentCode {
  code: string;
  expiresAtEpochMillis: number;
}

export async function createEnrollmentCode(
  agentName: string,
  ttlSeconds: number,
): Promise<CreatedEnrollmentCode | Failure> {
  const response = await post(
    '/api/v1/enrollment-codes',
    requestBody('CreateEnrollmentCodeRequest', { agentName, ttlSeconds }),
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
  return body as CreatedEnrollmentCode;
}

/**
 * Revocation is not deletion: the row stays and gains `revokedAt`, which is what lets the audit chain keep
 * naming the machine it describes. The live session is closed as part of the same act.
 */
export async function revokeAgent(agentId: string): Promise<Agent | Failure> {
  const key = await takeCsrfKey();
  if (isFailure(key)) {
    return key;
  }
  const response = await call(`/api/v1/agents/${encodeURIComponent(agentId)}`, {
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
  return checkRecord<Agent>('AgentView', body);
}
