/**
 * AI provider catalogue, tenant model preferences and the SSE chat boundary.
 *
 * The temporary contract in `.trae/specs/ai-provider-chat/api-contract.md` owns these DTOs until the
 * backend generator learns the records. Request bodies are deliberately plain values: `requestBody`
 * would reject fields the checked-in generated contract does not know yet. Every path is still cast at
 * this one boundary to the generated route union; screens never bypass `./api` or construct requests.
 */

import {
  answered,
  call,
  classify,
  isFailure,
  jsonOrFail,
  noContent,
  takeCsrfKey,
  write,
  type Failure,
} from './core';
import type { ApiCallPath } from './routes';

const AI_BASE = '/api/v1/ai';

function aiPath(suffix: string): ApiCallPath {
  return `${AI_BASE}${suffix}` as ApiCallPath;
}

export type AiModelType = 'CHAT' | 'EMBEDDING';
export type AiConfigSource = 'PROVIDER' | 'LEGACY' | 'DEPLOYMENT' | 'NONE';
export type AiCheckCategory =
  | 'OK'
  | 'AUTH'
  | 'MODEL'
  | 'RATE_LIMIT'
  | 'TIMEOUT'
  | 'UNREACHABLE'
  | 'INVALID_REQUEST';

export interface AiProviderView {
  id: string;
  providerCode: string;
  name: string;
  logoKey: string | null;
  baseUrl: string;
  capabilities: string[];
  sortOrder: number;
  enabled: boolean;
  hasCredential: boolean;
  selectedModelCount: number;
  createdAtEpochMillis: number;
  updatedAtEpochMillis: number;
}

export interface AiProviderBody {
  providerCode: string;
  name: string;
  logoKey?: string | null;
  baseUrl: string;
  capabilities: string[];
  sortOrder?: number;
  enabled?: boolean;
}

export interface AiModelView {
  id: string;
  providerId: string;
  providerCode: string;
  providerName: string;
  providerEnabled: boolean;
  modelType: AiModelType;
  modelName: string;
  displayName: string;
  defaultParams: Record<string, unknown>;
  extData: Record<string, unknown>;
  sortOrder: number;
  enabled: boolean;
  tenantEnabled: boolean;
  isDefault: boolean;
  paramsOverride: Record<string, unknown>;
  hasCredential: boolean;
  usable: boolean;
}

export interface AiModelBody {
  providerId: string;
  modelType: AiModelType;
  modelName: string;
  displayName: string;
  defaultParams?: Record<string, unknown>;
  extData?: Record<string, unknown>;
  sortOrder?: number;
  enabled?: boolean;
}

export interface AiPreferenceBody {
  enabled?: boolean;
  isDefault?: boolean;
  paramsOverride?: Record<string, unknown> | null;
}

export interface AiCheckView {
  ok: boolean;
  category: AiCheckCategory;
  detail: string;
  model: string | null;
}

export interface AiConfigView {
  source: AiConfigSource;
  modelId: string | null;
  providerId: string | null;
  providerName: string | null;
  model: string | null;
  displayName: string | null;
  baseUrl: string | null;
  apiKeyMasked: string;
  tenantOverride: boolean;
  legacyVariablesPresent: boolean;
  chatAvailable: boolean;
  embeddingAvailable: boolean;
}

export interface AiMessage {
  role: 'user' | 'assistant' | 'system';
  content: string;
}

export interface AiChatBody {
  prompt?: string | null;
  messages?: AiMessage[] | null;
  modelId?: string | null;
  structured?: boolean | null;
  mcpServerIds?: string[] | null;
  datasetIds?: string[] | null;
  kbSearch?: boolean | null;
}

export interface KbTraceEvent {
  stage: string;
  status: string;
  millis: number;
  detail: string | null;
}

export interface KbSourceEvent {
  documentId: string;
  datasetId: string | null;
  documentTitle: string | null;
  heading: string | null;
  score: number;
  ordinal: number;
}

export interface McpToolTraceEvent {
  callId: string;
  serverId: string;
  serverName: string;
  toolName: string;
  status: 'RUNNING' | 'OK' | 'ERROR' | 'DENIED' | 'CANCELLED' | 'TIMEOUT' | string;
  argumentsMasked?: string | null;
  outputExcerptMasked?: string | null;
  isError?: boolean;
  durationMillis?: number;
}

async function readJson<T>(path: ApiCallPath): Promise<T | Failure> {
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

async function writeJson<T>(
  method: 'POST' | 'PUT',
  path: ApiCallPath,
  payload: unknown,
): Promise<T | Failure> {
  const response = await write(method, path, payload);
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

export function listAiProviders(): Promise<AiProviderView[] | Failure> {
  return readJson<AiProviderView[]>(aiPath('/providers'));
}

export function listAiModels(
  providerId?: string,
  type?: AiModelType,
): Promise<AiModelView[] | Failure> {
  const query = new URLSearchParams();
  if (providerId !== undefined && providerId !== '') {
    query.set('providerId', providerId);
  }
  if (type !== undefined) {
    query.set('type', type);
  }
  const suffix = query.size === 0 ? '/models' : `/models?${query.toString()}`;
  return readJson<AiModelView[]>(aiPath(suffix));
}

export function readAiConfig(): Promise<AiConfigView | Failure> {
  return readJson<AiConfigView>(aiPath('/config'));
}

export function createAiProvider(body: AiProviderBody): Promise<AiProviderView | Failure> {
  return writeJson('POST', aiPath('/providers'), body);
}

export function updateAiProvider(
  id: string,
  body: AiProviderBody,
): Promise<AiProviderView | Failure> {
  return writeJson('PUT', aiPath(`/providers/${encodeURIComponent(id)}`), body);
}

export function deleteAiProvider(id: string): Promise<true | Failure> {
  return noContentResponse(write('DELETE', aiPath(`/providers/${encodeURIComponent(id)}`)));
}

export function sortAiProviders(ids: string[]): Promise<true | Failure> {
  return noContentResponse(write('PUT', aiPath('/providers/sort'), { ids }));
}

export function createAiModel(body: AiModelBody): Promise<AiModelView | Failure> {
  return writeJson('POST', aiPath('/models'), body);
}

export function updateAiModel(id: string, body: AiModelBody): Promise<AiModelView | Failure> {
  return writeJson('PUT', aiPath(`/models/${encodeURIComponent(id)}`), body);
}

export function deleteAiModel(id: string): Promise<true | Failure> {
  return noContentResponse(write('DELETE', aiPath(`/models/${encodeURIComponent(id)}`)));
}

export function sortAiModels(providerId: string, ids: string[]): Promise<true | Failure> {
  return noContentResponse(write('PUT', aiPath('/models/sort'), { ids, providerId }));
}

export function putAiCredential(providerId: string, apiKey: string): Promise<true | Failure> {
  return noContentResponse(
    write('PUT', aiPath(`/providers/${encodeURIComponent(providerId)}/credential`), { apiKey }),
  );
}

export function deleteAiCredential(providerId: string): Promise<true | Failure> {
  return noContentResponse(
    write('DELETE', aiPath(`/providers/${encodeURIComponent(providerId)}/credential`)),
  );
}

export function checkAiProvider(
  providerId: string,
  apiKey?: string,
): Promise<AiCheckView | Failure> {
  return writeJson('POST', aiPath(`/providers/${encodeURIComponent(providerId)}/check`), {
    ...(apiKey === undefined ? {} : { apiKey }),
  });
}

export function putAiPreference(
  modelId: string,
  body: AiPreferenceBody,
): Promise<AiModelView | Failure> {
  return writeJson('PUT', aiPath(`/models/${encodeURIComponent(modelId)}/preference`), {
    ...body,
    // P0 exposes no inference knobs, and the backend accepts only an empty override object/null.
    paramsOverride: {},
  });
}

async function noContentResponse(pending: ReturnType<typeof write>): Promise<true | Failure> {
  return noContent(await pending);
}

export interface AiSseEvent {
  event: string;
  data: string;
}

export interface ParsedSseBuffer {
  events: AiSseEvent[];
  remainder: string;
}

/**
 * Extract complete SSE events from an arbitrary chunk boundary. The returned remainder is carried into
 * the next read; `data:` lines are joined with `\n` exactly as the SSE specification requires. Delta data
 * is raw text, so it must never be JSON-decoded here.
 */
export function parseSseBuffer(buffer: string): ParsedSseBuffer {
  const events: AiSseEvent[] = [];
  let rest = buffer;
  for (;;) {
    const match = /\r\n\r\n|\n\n|\r\r/.exec(rest);
    if (match === null || match.index === undefined) {
      break;
    }
    const block = rest.slice(0, match.index);
    rest = rest.slice(match.index + match[0].length);
    const data: string[] = [];
    let event = 'message';
    for (const line of block.split(/\r\n|\n|\r/)) {
      if (line === '' || line.startsWith(':')) {
        continue;
      }
      const colon = line.indexOf(':');
      const field = colon < 0 ? line : line.slice(0, colon);
      let value = colon < 0 ? '' : line.slice(colon + 1);
      if (value.startsWith(' ')) {
        value = value.slice(1);
      }
      if (field === 'event') {
        event = value;
      } else if (field === 'data') {
        data.push(value);
      }
    }
    if (data.length > 0) {
      events.push({ event, data: data.join('\n') });
    }
  }
  return { events, remainder: rest };
}

export interface AiChatStreamOptions {
  signal?: AbortSignal;
  /** Overall deadline for the whole exchange, in milliseconds; 0 disables it. */
  timeoutMillis?: number;
  onDelta: (delta: string) => void;
  onDone: (data: string) => void;
  onToolEvent?: (event: 'tool_start' | 'tool_result', tool: McpToolTraceEvent) => void;
  onRunStarted?: (runId: string) => void;
  onKbTrace?: (trace: KbTraceEvent) => void;
  onKbSources?: (sources: KbSourceEvent[]) => void;
  onError?: (category: string) => void;
}

/**
 * Reads one chunk, or rejects as soon as the combined signal aborts.
 *
 * A real fetch tears its body down with the request signal, but an intercepted or stubbed transport may hand
 * back a stream that never hears about the abort - a hanging read would freeze the caller exactly like the dead
 * connection the deadline exists to describe. Racing the read keeps the deadline meaningful for every transport.
 */
async function readChunk(
  reader: ReadableStreamDefaultReader<Uint8Array>,
  signal: AbortSignal | undefined,
): Promise<ReadableStreamReadResult<Uint8Array>> {
  if (signal === undefined) {
    return reader.read();
  }
  let onAbort: (() => void) | undefined;
  const aborted = new Promise<never>((_, reject) => {
    onAbort = () => reject(new DOMException('The stream was aborted.', 'AbortError'));
    if (signal.aborted) {
      onAbort();
    } else {
      signal.addEventListener('abort', onAbort, { once: true });
    }
  });
  try {
    return await Promise.race([reader.read(), aborted]);
  } finally {
    if (onAbort !== undefined) {
      signal.removeEventListener('abort', onAbort);
    }
  }
}

/**
 * Chat is separate from `write`: the response is an event stream, so buffering it through the ordinary
 * JSON helpers would hide every delta. CSRF still comes from the existing handshake and non-2xx answers
 * go through the same classifier. Abort is a local stop, not a protocol error; a stream that outlives its
 * deadline is answered like any other unreachable control plane, because the operator sees no difference
 * between a dead connection and one that never finished.
 */
export async function streamAiChat(
  body: AiChatBody,
  options: AiChatStreamOptions,
): Promise<Failure | null> {
  const csrf = await takeCsrfKey();
  if (isFailure(csrf)) {
    return csrf;
  }
  const timeout = options.timeoutMillis ?? 300_000;
  const deadline = timeout > 0 ? AbortSignal.timeout(timeout) : undefined;
  const caller = options.signal ?? undefined;
  const signal =
    deadline === undefined
      ? caller
      : caller === undefined
        ? deadline
        : AbortSignal.any([caller, deadline]);
  const timedOut = () =>
    deadline !== undefined && signal?.aborted === true && caller?.aborted !== true;
  let response: Response;
  try {
    response = await fetch(aiPath('/chat'), {
      method: 'POST',
      credentials: 'same-origin',
      headers: {
        Accept: 'text/event-stream',
        'Content-Type': 'application/json',
        [csrf.headerName]: csrf.token,
      },
      body: JSON.stringify(body),
      signal,
    });
  } catch (error) {
    if (caller?.aborted === true) {
      return null;
    }
    if (timedOut()) {
      return {
        kind: 'unreachable',
        code: null,
        message: { key: 'failure.unreachable' },
        detail: { key: 'failure.timeoutDetail', params: { timeout: String(timeout) } },
      };
    }
    return {
      kind: 'unreachable',
      code: null,
      message: {
        text:
          error instanceof Error && error.message.length > 0 ? error.message : 'AI stream failed',
      },
      detail: { key: 'failure.unreachable' },
    };
  }

  if (!response.ok) {
    return classify(response, await answered(response));
  }
  if (response.body === null) {
    return {
      kind: 'unreachable',
      code: null,
      message: { key: 'failure.unreachable' },
      detail: { key: 'ai.stream.empty' },
    };
  }

  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  let streamError: Failure | null = null;

  const dispatch = (event: AiSseEvent): 'continue' | 'done' | 'error' => {
    if (event.event === 'delta') {
      options.onDelta(event.data);
      return 'continue';
    }
    if (event.event === 'run_started') {
      try {
        const payload = JSON.parse(event.data) as { runId?: unknown };
        if (typeof payload.runId === 'string') options.onRunStarted?.(payload.runId);
      } catch {
        // A malformed optional trace event must not turn a valid answer into a chat failure.
      }
      return 'continue';
    }
    if (event.event === 'tool_start' || event.event === 'tool_result') {
      try {
        const payload = JSON.parse(event.data) as McpToolTraceEvent;
        if (typeof payload.callId === 'string') options.onToolEvent?.(event.event, payload);
      } catch {
        // Tool traces are auxiliary; model text remains the primary response.
      }
      return 'continue';
    }
    if (event.event === 'kb_trace') {
      try {
        const payload = JSON.parse(event.data) as KbTraceEvent;
        options.onKbTrace?.(payload);
      } catch {
        // Auxiliary trace; never turn a valid answer into a chat failure.
      }
      return 'continue';
    }
    if (event.event === 'kb_sources') {
      try {
        const payload = JSON.parse(event.data) as KbSourceEvent[];
        options.onKbSources?.(payload);
      } catch {
        // Auxiliary sources; never turn a valid answer into a chat failure.
      }
      return 'continue';
    }
    if (event.event === 'done') {
      options.onDone(event.data);
      return 'done';
    }
    if (event.event === 'error') {
      options.onError?.(event.data);
      streamError = {
        kind: 'unknown',
        code: event.data,
        message: { key: 'ai.stream.error', params: { code: event.data } },
      };
      return 'error';
    }
    return 'continue';
  };

  try {
    for (;;) {
      const { done, value } = await readChunk(reader, signal);
      if (done) {
        break;
      }
      buffer += decoder.decode(value, { stream: true });
      const parsed = parseSseBuffer(buffer);
      buffer = parsed.remainder;
      for (const event of parsed.events) {
        const outcome = dispatch(event);
        if (outcome === 'done') {
          await reader.cancel().catch(() => {});
          return null;
        }
        if (outcome === 'error') {
          await reader.cancel().catch(() => {});
          return streamError;
        }
      }
    }
    buffer += decoder.decode();
    if (buffer.trim().length > 0) {
      const parsed = parseSseBuffer(`${buffer}\n\n`);
      for (const event of parsed.events) {
        const outcome = dispatch(event);
        if (outcome === 'done') {
          await reader.cancel().catch(() => {});
          return null;
        }
        if (outcome === 'error') {
          return streamError;
        }
      }
    }
  } catch (error) {
    if (caller?.aborted === true) {
      return null;
    }
    if (timedOut()) {
      return {
        kind: 'unreachable',
        code: null,
        message: { key: 'failure.unreachable' },
        detail: { key: 'failure.timeoutDetail', params: { timeout: String(timeout) } },
      };
    }
    return {
      kind: 'unreachable',
      code: null,
      message: {
        text:
          error instanceof Error && error.message.length > 0 ? error.message : 'AI stream failed',
      },
      detail: { key: 'ai.stream.interrupted' },
    };
  }
  return streamError;
}
