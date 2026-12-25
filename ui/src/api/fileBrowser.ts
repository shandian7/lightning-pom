// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * The read-only agent file browser. It names roots, lists one directory and reads a bounded text
 * preview; there is no write function here, which is the point of the slice.
 */
import { answered, call, classify, isFailure, jsonOrFail, type Failure } from './core';
import type { ApiCallPath } from './routes';

export interface FileEntry {
  name: string;
  path: string;
  directory: boolean;
  sizeBytes: number;
  modifiedAtEpochMillis: number;
}

/**
 * The number of names the agent protocol allows in one directory listing. It mirrors the protocol's
 * `FileManageRequest.MAX_LIST_ENTRIES`; the browser asks for the whole window because the protocol has
 * no paging for a directory - a smaller window would drop whatever it did not fit.
 */
export const MAX_LIST_ENTRIES = 1_000;

/** One directory's names, and whether the directory held more than the window allowed. */
export interface FileListing {
  entries: FileEntry[];
  /** The directory was longer than the window, so this is not the whole directory. */
  truncated: boolean;
}

export interface AgentFileText {
  text: string | null;
  sizeBytes: number;
  truncated: boolean;
  binary: boolean;
}

export async function listAgentFileRoots(agentId: string): Promise<FileEntry[] | Failure> {
  const response = await call(
    `/api/v1/agents/${encodeURIComponent(agentId)}/files/roots` as ApiCallPath,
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
  return body as FileEntry[];
}

export async function browseAgentFiles(
  agentId: string,
  rootId: string,
  path: string,
  limit = MAX_LIST_ENTRIES,
): Promise<FileListing | Failure> {
  const query = `rootId=${encodeURIComponent(rootId)}&path=${encodeURIComponent(path)}&limit=${limit}`;
  const response = await call(
    `/api/v1/agents/${encodeURIComponent(agentId)}/files/browse?${query}` as ApiCallPath,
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
  // The truncation fact travels in a header on purpose, the same way the docker listings carry it: the
  // body keeps the array shape every client already reads, and a listing that stopped early says so
  // instead of reading as the whole directory.
  const truncated = response.headers.get('X-LightningPom-Truncated') === 'true';
  return { entries: body as FileEntry[], truncated };
}

export async function readAgentFileText(
  agentId: string,
  rootId: string,
  path: string,
  offset = 0,
  limit = 65_536,
): Promise<AgentFileText | Failure> {
  const query =
    `rootId=${encodeURIComponent(rootId)}&path=${encodeURIComponent(path)}` +
    `&offset=${offset}&limit=${limit}`;
  const response = await call(
    `/api/v1/agents/${encodeURIComponent(agentId)}/files/text?${query}` as ApiCallPath,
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
  return body as AgentFileText;
}
