// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { PermissionView } from '../api/api';
import type { Reporter } from '../components/FailureAlert';
import { FailureReporterProvider } from '../components/FailureReporter';
import { PermissionProvider } from '../permissions/PermissionProvider';
import { PERMISSIVE } from '../test/permissions';
import { McpScreen } from './Mcp';

const report: Reporter = () => () => {};

function permissions(actions: string[], platformAdmin = false): PermissionView {
  return { ...PERMISSIVE, platformAdmin, actions, menus: [] };
}

function renderMcp(actions: string[], platformAdmin = false) {
  return render(
    <PermissionProvider tenant="t-1" loader={async () => permissions(actions, platformAdmin)}>
      <FailureReporterProvider report={report}>
        <McpScreen />
      </FailureReporterProvider>
    </PermissionProvider>,
  );
}

beforeEach(() => {
  window.location.hash = '#/mcp';
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: string | URL) => {
      const url = String(input);
      const body = url.includes('/mcp-servers')
        ? { records: [], total: 0, size: 10, current: 1, pages: 0 }
        : { records: [], total: 0, size: 10, current: 1, pages: 0 };
      return new Response(JSON.stringify(body), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      });
    }),
  );
});

afterEach(() => {
  cleanup();
  window.location.hash = '';
  vi.unstubAllGlobals();
});

describe('MCP screen tabs', () => {
  it('shows only external services to a manager with only MANAGE_MCP_SERVERS', async () => {
    renderMcp(['MANAGE_MCP_SERVERS']);
    expect(await screen.findByRole('tab', { name: /外部服务/ })).toBeTruthy();
    expect(screen.queryByRole('tab', { name: /接入凭证/ })).toBeNull();
    expect(await screen.findByRole('button', { name: /新增外部服务/ })).toBeTruthy();
  });

  it('shows only access credentials to a manager with only MANAGE_MCP_CLIENTS', async () => {
    window.location.hash = '#/mcp/clients';
    renderMcp(['MANAGE_MCP_CLIENTS']);
    expect(await screen.findByRole('tab', { name: /接入凭证/ })).toBeTruthy();
    expect(screen.queryByRole('tab', { name: /外部服务/ })).toBeNull();
    expect(await screen.findByRole('button', { name: '注册客户端' })).toBeTruthy();
  });

  it('shows both tabs to a platform administrator and keeps the existing client workflow', async () => {
    const user = userEvent.setup();
    renderMcp([], true);
    expect(await screen.findByRole('tab', { name: /外部服务/ })).toBeTruthy();
    expect(screen.getByRole('tab', { name: /接入凭证/ })).toBeTruthy();
    await user.click(screen.getByRole('tab', { name: /接入凭证/ }));
    expect(await screen.findByRole('button', { name: '注册客户端' })).toBeTruthy();
  });

  it('redirects a direct forbidden clients URL to the permitted server tab', async () => {
    window.location.hash = '#/mcp/clients';
    renderMcp(['MANAGE_MCP_SERVERS']);
    await waitFor(() => expect(window.location.hash).toBe('#/mcp/servers'));
    expect(screen.queryByRole('tab', { name: /接入凭证/ })).toBeNull();
  });
});
