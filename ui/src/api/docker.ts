/**
 * The Docker console against one agent: the four read lists, the container lifecycle, the log stream, the
 * interactive exec sessions, image pull/remove and the tenant's private registry credentials. Every route
 * here is the console reading a shape the backend slices already guard: the failure four-state (409 the
 * machine has no engine, 502 the engine failed, 504 it timed out, 503 no live session on this instance)
 * travels as the same `Failure` every other domain classifies, so the screens never branch on Docker
 * specifics.
 *
 * <p>Two routes are streams rather than request/answer pairs, and both opt out of the read deadline on
 * purpose: a followed log is quiet for as long as its container is, and an exec session lives as long as
 * the process does. What the backend says about slowness arrives inside the stream (`failed` events), not
 * as a status line the client could have read too late.
 */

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
  unreachableFailure,
  write,
  type Failure,
  type Page,
} from './core';
import type { ApiCallPath } from './routes';
import { checkRecord, requestBody } from './contract';

/** The generated record names, so a misspelled one is a compile error and not a runtime surprise. */
type RecordName = Parameters<typeof checkRecord>[0];

/** One container on one machine. `state` is the engine's own (running/exited/...); `status` is its human line. */
export interface ContainerView {
  id: string;
  name: string;
  image: string;
  state: string;
  status: string;
}

export interface ImageView {
  id: string;
  repoTags: string[];
  sizeBytes: number;
  createdEpochSeconds: number;
}

export interface NetworkView {
  id: string;
  name: string;
  driver: string;
  scope: string;
}

export interface VolumeView {
  name: string;
  driver: string;
  mountpoint: string;
}

/** A private registry credential row. The secret itself never comes back - not in plaintext, not in a digest. */
export interface RegistryView {
  id: string;
  host: string;
  username: string;
  createdBy: string;
  /** The readable name behind `createdBy`; null when no account answers, so the id stays the handle. */
  createdByName?: string | null;
  createdAtEpochMillis: number;
}

/** One open pull. The 202 only says "started"; the progress lives on the view. */
export interface PullAccepted {
  pullId: string;
}

export interface PullView {
  id: string;
  image: string;
  state: 'RUNNING' | 'SUCCEEDED' | 'FAILED';
  status: string;
  current: number | null;
  total: number | null;
  reason: string | null;
  /** The service record's own stamp; the controller returns it unwrapped, so it is an ISO-8601 string. */
  updatedAt: string;
}

/** The one audit row an exec open writes names the container, the user and an argv summary - never input or output. */
export interface ExecAccepted {
  execId: string;
}

export interface ExecChunk {
  seq: number;
  stream: 'STDOUT' | 'STDERR';
  text: string;
}

/** One poll of an exec session. `after` is the caller's last `seq`, so a poll is incremental; `exitCode`
 * appears only after the process exited (`-1`: the engine could no longer read it), `failed` only after a
 * failure or a cancellation, and `running` is false once either terminal is known. */
export interface ExecView {
  chunks: ExecChunk[];
  exitCode: number | null;
  failed: string | null;
  running: boolean;
}

/** One event of the log NDJSON stream: text chunks, then exactly one terminal line. */
export type LogStreamEvent =
  | { kind: 'text'; text: string }
  | { kind: 'closed'; reason: 'COMPLETED' | 'CANCELLED' }
  | { kind: 'failed'; reason: string };

async function listRows<T>(
  path: ApiCallPath,
  record: RecordName,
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

export async function listContainers(
  agentId: string,
): Promise<{ rows: ContainerView[]; truncated: boolean } | Failure> {
  return listRows<ContainerView>(`/api/v1/agents/${agentId}/docker/containers`, 'ContainerView');
}

export async function listImages(
  agentId: string,
): Promise<{ rows: ImageView[]; truncated: boolean } | Failure> {
  return listRows<ImageView>(`/api/v1/agents/${agentId}/docker/images`, 'ImageView');
}

export async function listNetworks(
  agentId: string,
): Promise<{ rows: NetworkView[]; truncated: boolean } | Failure> {
  return listRows<NetworkView>(`/api/v1/agents/${agentId}/docker/networks`, 'NetworkView');
}

export async function listVolumes(
  agentId: string,
): Promise<{ rows: VolumeView[]; truncated: boolean } | Failure> {
  return listRows<VolumeView>(`/api/v1/agents/${agentId}/docker/volumes`, 'VolumeView');
}

export type ContainerAction = 'start' | 'stop' | 'restart' | 'pause' | 'unpause' | 'remove';

/** One lifecycle write. Only `remove` takes `force`; the others leave it off the query entirely. */
export async function containerAction(
  agentId: string,
  containerId: string,
  action: ContainerAction,
  force = false,
): Promise<true | Failure> {
  const query = action === 'remove' && force ? '?force=true' : '';
  const response = await post(
    `/api/v1/agents/${agentId}/docker/containers/${containerId}/${action}${query}`,
    undefined,
    { timeoutMillis: 0 },
  );
  return noContent(response);
}

/**
 * Reads a container's log. `follow=false` answers a tail snapshot that ends with `closed:COMPLETED`;
 * `follow=true` keeps the body open after the snapshot, which is why the deadline is opted out and the
 * caller owns an `AbortSignal`. The terminal line is exactly one event, and a failure after the headers
 * have gone out arrives as that event too - not as a status the reader already missed.
 */
export async function openLogStream(
  agentId: string,
  containerId: string,
  tail: number,
  follow: boolean,
  signal: AbortSignal,
  onEvent: (event: LogStreamEvent) => void,
): Promise<Failure | null> {
  const response = await call(
    `/api/v1/agents/${agentId}/docker/containers/${containerId}/logs?tail=${tail}&follow=${follow}`,
    { signal },
    { timeoutMillis: 0 },
  );
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok || response.body === null) {
    return classify(response, await answered(response));
  }
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) {
        break;
      }
      buffer += decoder.decode(value, { stream: true });
      let newline = buffer.indexOf('\n');
      while (newline >= 0) {
        const line = buffer.slice(0, newline).trim();
        buffer = buffer.slice(newline + 1);
        const event = parseLogLine(line);
        if (event !== null) {
          onEvent(event);
        }
        newline = buffer.indexOf('\n');
      }
    }
  } catch (error) {
    // Stopping a followed log is an abort, not a failure: the caller asked for the stream to end. A dropped
    // connection is the same fact as any other unanswered read, so it travels as a Failure.
    if (signal.aborted) {
      return null;
    }
    return unreachableFailure(error);
  }
  const rest = (buffer + decoder.decode()).trim();
  if (rest.length > 0) {
    const event = parseLogLine(rest);
    if (event !== null) {
      onEvent(event);
    }
  }
  return null;
}

export function parseLogLine(line: string): LogStreamEvent | null {
  if (line.length === 0) {
    return null;
  }
  let parsed: object;
  try {
    parsed = JSON.parse(line) as object;
  } catch {
    return { kind: 'failed', reason: 'MALFORMED_EVENT' };
  }
  if ('text' in parsed && typeof parsed.text === 'string') {
    return { kind: 'text', text: parsed.text };
  }
  if ('closed' in parsed && typeof parsed.closed === 'string') {
    return { kind: 'closed', reason: parsed.closed as 'COMPLETED' | 'CANCELLED' };
  }
  if ('failed' in parsed && typeof parsed.failed === 'string') {
    return { kind: 'failed', reason: parsed.failed };
  }
  return { kind: 'failed', reason: 'MALFORMED_EVENT' };
}

export async function openExec(
  agentId: string,
  containerId: string,
  command: string[],
  user?: string,
): Promise<ExecAccepted | Failure> {
  const response = await post(
    `/api/v1/agents/${agentId}/docker/containers/${containerId}/exec`,
    requestBody('ExecRequest', {
      command,
      ...(user !== undefined && user.length > 0 ? { user } : {}),
    }),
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
  return checkRecord<ExecAccepted>('ExecAccepted', body);
}

export async function viewExec(
  agentId: string,
  containerId: string,
  execId: string,
  after: number,
): Promise<ExecView | Failure> {
  const response = await call(
    `/api/v1/agents/${agentId}/docker/containers/${containerId}/exec/${execId}?after=${after}`,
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
  return body as ExecView;
}

/** One already-validated write to the process's stdin. A session that just ended still answers 204. */
export async function inputExec(
  agentId: string,
  containerId: string,
  execId: string,
  text: string,
): Promise<true | Failure> {
  const response = await post(
    `/api/v1/agents/${agentId}/docker/containers/${containerId}/exec/${execId}/input`,
    requestBody('ExecInputRequest', { text }),
    { timeoutMillis: 0 },
  );
  return noContent(response);
}

/** Closes stdin - an end of input, not an end of the process. */
export async function closeExecInput(
  agentId: string,
  containerId: string,
  execId: string,
): Promise<true | Failure> {
  const response = await post(
    `/api/v1/agents/${agentId}/docker/containers/${containerId}/exec/${execId}/close`,
    undefined,
    { timeoutMillis: 0 },
  );
  return noContent(response);
}

/** Cancels the session; the process is stopped and the handle released. Idempotent once it ended. */
export async function cancelExec(
  agentId: string,
  containerId: string,
  execId: string,
): Promise<true | Failure> {
  // A write, so it goes through the CSRF handshake like every other mutation: a bare DELETE is refused by
  // the security chain (the agent-session exemption covers the tunnel, not this route).
  const response = await write(
    'DELETE',
    `/api/v1/agents/${agentId}/docker/containers/${containerId}/exec/${execId}`,
    undefined,
    { timeoutMillis: 0 },
  );
  return noContent(response);
}

export async function pullImage(
  agentId: string,
  image: string,
  registryHost?: string,
): Promise<PullAccepted | Failure> {
  const response = await post(
    `/api/v1/agents/${agentId}/docker/images/pull`,
    requestBody('PullRequest', {
      image,
      ...(registryHost !== undefined && registryHost.length > 0 ? { registryHost } : {}),
    }),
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
  return checkRecord<PullAccepted>('PullAccepted', body);
}

export async function readPull(agentId: string, pullId: string): Promise<PullView | Failure> {
  const response = await call(`/api/v1/agents/${agentId}/docker/images/pulls/${pullId}`);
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
  return body as PullView;
}

export async function removeImage(
  agentId: string,
  image: string,
  force: boolean,
): Promise<true | Failure> {
  const response = await post(
    `/api/v1/agents/${agentId}/docker/images/remove`,
    requestBody('RemoveImageRequest', { image, force }),
  );
  return noContent(response);
}

export async function listRegistries(
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<RegistryView> | Failure> {
  const response = await call(pageUrl('/api/v1/docker-registries', current, size));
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
  const page = parsed as Page<RegistryView>;
  return {
    ...page,
    records: page.records.map((row) => checkRecord<RegistryView>('RegistryView', row)),
  };
}

export async function createRegistry(
  host: string,
  username: string,
  secret: string,
): Promise<RegistryView | Failure> {
  const response = await post(
    '/api/v1/docker-registries',
    requestBody('CreateRegistry', { host, username, secret }),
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
  return checkRecord<RegistryView>('RegistryView', body);
}

export async function deleteRegistry(id: string): Promise<true | Failure> {
  const response = await write('DELETE', `/api/v1/docker-registries/${id}`);
  return noContent(response);
}
