/**
 * Tenant-owned remote MCP servers and their reviewed tool catalogues.
 *
 * The generated route/request contract does not know these endpoints yet. Until the backend contract is
 * regenerated, every provisional path is cast at this one boundary, exactly as in `ai.ts`; screens still go
 * through `./api`, `call`/`write`, CSRF handling and the shared failure classifier. Do not edit the generated
 * module to make these calls compile.
 */

import {
  DEFAULT_PAGE_SIZE,
  answered,
  call,
  classify,
  isFailure,
  jsonOrFail,
  noContent,
  write,
  type Failure,
  type Page,
} from './core';
import type { ApiCallPath } from './routes';

const MCP_SERVERS_BASE = '/api/v1/mcp-servers';

function mcpServerPath(suffix = ''): ApiCallPath {
  return `${MCP_SERVERS_BASE}${suffix}` as ApiCallPath;
}

function queryPath(
  suffix: string,
  current: number,
  size: number,
  filters: Record<string, string | boolean | null | undefined>,
): ApiCallPath {
  const query = new URLSearchParams();
  query.set('current', String(current));
  query.set('size', String(size));
  for (const [key, value] of Object.entries(filters)) {
    if (value !== undefined && value !== null && value !== '') {
      query.set(key, String(value));
    }
  }
  return mcpServerPath(`${suffix}?${query.toString()}`);
}

export type McpServerTransport = 'STREAMABLE';
export type McpReviewStatus = 'PENDING' | 'APPROVED' | 'BLOCKED';
export type McpRiskClass = 'READ_ONLY' | 'WRITE';
export type McpToolPresent = boolean;
export type McpConnectionCategory =
  | 'OK'
  | 'AUTH'
  | 'TIMEOUT'
  | 'UNREACHABLE'
  | 'PROTOCOL'
  | 'URL_BLOCKED'
  | 'REDIRECT_BLOCKED'
  | 'RESPONSE_TOO_LARGE';

export interface McpServerView {
  id: string;
  name: string;
  description: string | null;
  transport: McpServerTransport;
  url: string;
  enabled: boolean;
  requestTimeoutMillis: number;
  hasHeaders: boolean;
  headerNames: string[];
  createdBy: string;
  createdAtEpochMillis: number;
  updatedBy: string;
  updatedAtEpochMillis: number;
  totalToolCount: number;
  approvedToolCount: number;
  pendingToolCount: number;
  missingToolCount: number;
}

export interface McpServerBody {
  name: string;
  description?: string | null;
  url: string;
  /** null/omitted preserves headers on update; {} clears them; a non-empty object replaces all values. */
  headers?: Record<string, string> | null;
  enabled: boolean;
  requestTimeoutMillis: number;
}

export interface McpToolView {
  id: string;
  serverId: string;
  toolName: string;
  description: string | null;
  inputSchema: unknown;
  /** The complete discovered object, when the backend exposes it for faithful review. */
  definition: unknown;
  /** Same complete discovered object as JSON text; rendered as plain text, never as markup. */
  definitionJson: string | null;
  definitionSha256: string;
  annotations: unknown;
  present: boolean;
  reviewStatus: McpReviewStatus;
  riskClass: McpRiskClass | null;
  approvedDefinitionSha256: string | null;
  approvedBy: string | null;
  approvedAtEpochMillis: number | null;
  lastSeenAtEpochMillis: number;
  createdAtEpochMillis: number;
  updatedAtEpochMillis: number;
}

export interface McpToolReviewBody {
  decision: 'APPROVED' | 'BLOCKED';
  /** READ_ONLY for approval; null for BLOCKED. WRITE approval is rejected in P0. */
  riskClass: McpRiskClass | null;
}

export interface McpConnectionTestView {
  ok: boolean;
  category: McpConnectionCategory;
  protocolVersion: string | null;
  serverName: string | null;
  serverVersion: string | null;
  toolCount: number | null;
  message: string | null;
}

/**
 * The sync counters are provisional until the Java record and generated contract land. All are optional at
 * this boundary so an older/newer additive counter does not make a successful sync look failed; the UI only
 * reports the counters actually present.
 */
export interface McpToolSyncResult {
  /** Current store record names for the transactional discovery counters. */
  added?: number | null;
  changed?: number | null;
  missing?: number | null;
  total?: number | null;
  /** Explicit `*Count` spellings remain accepted while the HTTP DTO is being finalized. */
  addedCount?: number | null;
  newCount?: number | null;
  changedCount?: number | null;
  definitionChangedCount?: number | null;
  pendingCount?: number | null;
  pendingReviewCount?: number | null;
  missingCount?: number | null;
  totalCount?: number | null;
  toolCount?: number | null;
}

export interface McpSelectableServer {
  id: string;
  name: string;
  description: string | null;
  approvedToolCount: number;
}

/** Backend DTO-style alias kept for callers that use the `*View` naming convention. */
export type McpSelectableServerView = McpSelectableServer;

export type McpServerPage = Page<McpServerView>;
export type McpToolPage = Page<McpToolView>;

export interface McpServerListFilters {
  q?: string;
  enabled?: boolean | null;
}

export interface McpToolListFilters {
  reviewStatus?: McpReviewStatus | null;
  present?: boolean | null;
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
  payload?: unknown,
  timeoutMillis?: number,
): Promise<T | Failure> {
  const response = await write(method, path, payload, { timeoutMillis });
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

export function listMcpServers(
  current = 1,
  size = DEFAULT_PAGE_SIZE,
  filters: McpServerListFilters = {},
): Promise<McpServerPage | Failure> {
  return readJson<McpServerPage>(
    queryPath('', current, size, { q: filters.q, enabled: filters.enabled }),
  );
}

export function getMcpServer(id: string): Promise<McpServerView | Failure> {
  return readJson<McpServerView>(mcpServerPath(`/${encodeURIComponent(id)}`));
}

export function createMcpServer(body: McpServerBody): Promise<McpServerView | Failure> {
  return writeJson<McpServerView>('POST', mcpServerPath(), body);
}

export function updateMcpServer(id: string, body: McpServerBody): Promise<McpServerView | Failure> {
  return writeJson<McpServerView>('PUT', mcpServerPath(`/${encodeURIComponent(id)}`), body);
}

export async function deleteMcpServer(id: string): Promise<true | Failure> {
  return noContent(await write('DELETE', mcpServerPath(`/${encodeURIComponent(id)}`)));
}

/** A server-side connection attempt may legitimately take longer than an ordinary control-plane read. */
export function testMcpServer(id: string): Promise<McpConnectionTestView | Failure> {
  return writeJson<McpConnectionTestView>(
    'POST',
    mcpServerPath(`/${encodeURIComponent(id)}/test`),
    undefined,
    130_000,
  );
}

/** Full discovery can page through a large catalogue, so it gets its own long request window. */
export function syncMcpServerTools(id: string): Promise<McpToolSyncResult | Failure> {
  return writeJson<McpToolSyncResult>(
    'POST',
    mcpServerPath(`/${encodeURIComponent(id)}/tools/sync`),
    undefined,
    180_000,
  );
}

export function listMcpServerTools(
  serverId: string,
  current = 1,
  size = DEFAULT_PAGE_SIZE,
  filters: McpToolListFilters = {},
): Promise<McpToolPage | Failure> {
  return readJson<McpToolPage>(
    queryPath(`/${encodeURIComponent(serverId)}/tools`, current, size, {
      reviewStatus: filters.reviewStatus,
      present: filters.present,
    }),
  );
}

export function reviewMcpTool(
  serverId: string,
  toolId: string,
  body: McpToolReviewBody,
): Promise<McpToolView | Failure> {
  return writeJson<McpToolView>(
    'POST',
    mcpServerPath(`/${encodeURIComponent(serverId)}/tools/${encodeURIComponent(toolId)}/review`),
    body,
  );
}

/** Chat-only projection. It deliberately has no URL or header metadata. */
export function listSelectableMcpServers(): Promise<McpSelectableServer[] | Failure> {
  return readJson<McpSelectableServer[]>(mcpServerPath('/selectable'));
}
