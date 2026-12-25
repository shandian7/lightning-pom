// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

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
} from './core';

export interface McpClientView {
  id: string;
  clientId: string;
  name: string;
  role: string;
  tokenPrefix: string;
  createdBy: string;
  createdAt: string;
  revokedAt: string | null;
  lastUsedAt: string | null;
}

export interface McpClientRegistration {
  client: McpClientView;
  token: string;
}

export interface McpClientTest {
  ok: boolean;
  clientId: string;
  role: string;
  reason: string;
}

export async function listMcpClients(
  current = 1,
  size = DEFAULT_PAGE_SIZE,
): Promise<Page<McpClientView> | Failure> {
  const response = await call(pageUrl('/api/v1/mcp-clients', current, size));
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
  return parsed as Page<McpClientView>;
}

export async function registerMcpClient(
  name: string,
  clientId: string,
  role: string,
): Promise<McpClientRegistration | Failure> {
  const response = await post('/api/v1/mcp-clients', { name, clientId, role });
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
  return body as McpClientRegistration;
}

export async function revokeMcpClient(id: string): Promise<McpClientView | Failure> {
  const response = await write('DELETE', `/api/v1/mcp-clients/${id}`);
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
  return body as McpClientView;
}

export async function testMcpClient(id: string): Promise<McpClientTest | Failure> {
  const response = await post(`/api/v1/mcp-clients/${id}/test`, undefined);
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
  return body as McpClientTest;
}
