// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ReactNode } from 'react';
import { AssetDetail } from '../screens/assets/AssetDetail';
import { ConsoleMenu } from '../components/ConsoleMenu';
import { canOpenTab } from '../hooks/useTabVisibility';
import { RunPanel } from '../screens/scripts/RunPanel';
import { ScriptsScreen } from '../screens/Scripts';
import { PermissionProvider, usePermissions, type PermissionState } from './PermissionProvider';
import type { Tab } from '../tabs';
import type { AssetView, PermissionView, ScriptView } from '../api/api';
import type { Reporter } from '../components/FailureAlert';
import { FailureReporterProvider } from '../components/FailureReporter';

/**
 * The negative half of the permission surface. Every case renders the real gated component against a
 * snapshot that withholds one code and asserts the thing that code owns is absent - not merely disabled.
 * The snapshot is deliberately narrow (no platformAdmin, one action, the menus and buttons the screen
 * needs to mount at all), so an assertion that something is missing cannot be rescued by a permissive
 * neighbour.
 *
 * The two script cases and the asset case render their screen/component for real; the menu case renders
 * `ConsoleMenu` with the shell's own visibility rule, because that rule is one function of the snapshot
 * and a full `WorkConsole` mount would only add the tenant switcher's own read on top.
 */

const SCRIPT: ScriptView = {
  id: 'sc-1',
  name: 'restart-nginx',
  description: '',
  body: 'systemctl restart nginx',
  kind: 'SHELL',
  defaultArgs: '',
  createdAtEpochMillis: Date.parse('2026-11-12T00:00:00.000Z'),
  createdBy: 'admin',
  createdByName: 'Ann Admin',
  updatedAtEpochMillis: Date.parse('2026-11-13T00:00:00.000Z'),
  updatedBy: 'admin',
  updatedByName: 'Ann Admin',
};

const ASSET: AssetView = {
  id: 'a-1',
  name: 'edge-1',
  host: '10.0.0.1',
  port: 22,
  username: 'root',
  authType: 'PASSWORD',
  hostKeyFingerprint: null,
  remark: null,
  createdAtEpochMillis: Date.parse('2026-11-12T00:00:00.000Z'),
  updatedAtEpochMillis: Date.parse('2026-11-13T00:00:00.000Z'),
};

/** The narrow snapshot: a signed-in operator who may read scripts and open the two pages under test. */
function narrow(over: Partial<PermissionView> = {}): PermissionView {
  return {
    userId: 'u-1',
    tenantId: 't-1',
    platformAdmin: false,
    roles: [],
    actions: ['READ_SCRIPTS'],
    menus: ['home', 'scripts', 'assets'],
    buttons: [],
    scopes: {},
    ...over,
  };
}

const write = vi.fn();
const report: Reporter = () => write;

/** The reads the script library and the run form make on mount; the tests below assert gates, not data. */
function json(body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status: 200,
    headers: { 'Content-Type': 'application/json', 'X-LightningPom-Truncated': 'false' },
  });
}

beforeEach(() => {
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string | URL) => {
      const text = String(url);
      if (text.startsWith('/api/v1/scripts')) {
        return Promise.resolve(
          json({ records: [SCRIPT], total: 1, size: 10, current: 1, pages: 1 }),
        );
      }
      if (text.startsWith('/api/v1/agents')) {
        return Promise.resolve(json({ records: [], total: 0, size: 10, current: 1, pages: 0 }));
      }
      return Promise.resolve(json({ records: [], total: 0, size: 10, current: 1, pages: 0 }));
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  window.location.hash = '';
});

/**
 * Renders only once the snapshot has landed. The provider answers every gate with `false` while it is
 * still loading, so an "absent" assertion made in that window measures the loading state, not the
 * refusal - this stamp is the observable that separates the two.
 */
function Ready() {
  const permissions = usePermissions();
  return permissions.permissions === null ? null : <span data-testid="permissions-ready" />;
}

function renderWith(snapshot: PermissionView, ui: ReactNode) {
  return render(
    <PermissionProvider tenant="t-1" loader={async () => snapshot}>
      <FailureReporterProvider report={report}>{ui}</FailureReporterProvider>
      <Ready />
    </PermissionProvider>,
  );
}

/** The shell's own visibility rule, read from the real source rather than mirrored here. */
function visible(snapshot: PermissionView): (tab: string) => boolean {
  const state: PermissionState = {
    permissions: snapshot,
    loaded: true,
    failed: false,
    failure: null,
    can: (action) => snapshot.actions.includes(action),
    canMenu: (code) => snapshot.menus.includes(code),
    canButton: (code) => snapshot.buttons.includes(code),
    reload: async () => {},
  };
  return (tab) => canOpenTab(state, tab as Tab);
}

describe('the script library create entry', () => {
  it('is absent when the snapshot withholds scripts.create', async () => {
    renderWith(narrow(), <ScriptsScreen />);
    // Wait for the snapshot, not just the title: the title renders before the gates are answered.
    await screen.findByTestId('permissions-ready');
    expect(screen.queryByRole('button', { name: '新建脚本' })).toBeNull();
  });

  it('is present when the button code is granted', async () => {
    renderWith(narrow({ buttons: ['scripts.create'] }), <ScriptsScreen />);
    await waitFor(() => expect(screen.getByRole('button', { name: '新建脚本' })).toBeTruthy());
  });
});

describe('the script run submit', () => {
  it('is absent when the snapshot withholds agents.dispatch', async () => {
    renderWith(narrow(), <RunPanel script={SCRIPT} onRan={() => {}} />);
    await screen.findByTestId('permissions-ready');

    expect(screen.queryByRole('button', { name: /执行脚本/ })).toBeNull();
    // The form itself still renders: only the dispatch door is gone.
    expect(screen.getByText('systemctl restart nginx')).toBeTruthy();
  });

  it('is present when the button code is granted', async () => {
    renderWith(
      narrow({ buttons: ['agents.dispatch'] }),
      <RunPanel script={SCRIPT} onRan={() => {}} />,
    );

    // The snapshot loads asynchronously; the door opens once it lands.
    await waitFor(() => expect(screen.getByRole('button', { name: /执行脚本/ })).toBeTruthy());
  });
});

describe('the asset work tabs', () => {
  function renderAsset(snapshot: PermissionView) {
    return renderWith(
      snapshot,
      <AssetDetail
        assetId={ASSET.id}
        initialAsset={ASSET}
        section="connection"
        onSection={() => {}}
        onBack={() => {}}
        onListChanged={() => {}}
      />,
    );
  }

  it('shows neither work tab when both button codes are withheld', async () => {
    renderAsset(narrow());
    await screen.findByTestId('permissions-ready');
    expect(screen.queryByRole('tab', { name: '终端' })).toBeNull();
    expect(screen.queryByRole('tab', { name: '文件' })).toBeNull();
  });

  it('shows exactly the granted work tab', async () => {
    renderAsset(narrow({ buttons: ['assets.terminal'] }));
    await screen.findByRole('tab', { name: '连接与主机键' });
    expect(screen.getByRole('tab', { name: '终端' })).toBeTruthy();
    expect(screen.queryByRole('tab', { name: '文件' })).toBeNull();
  });

  it('shows the file tab when only assets.files is granted', async () => {
    renderAsset(narrow({ buttons: ['assets.files'] }));
    await screen.findByRole('tab', { name: '连接与主机键' });
    expect(screen.getByRole('tab', { name: '文件' })).toBeTruthy();
    expect(screen.queryByRole('tab', { name: '终端' })).toBeNull();
  });
});

describe('the console menu under a narrow snapshot', () => {
  it('hides every page the snapshot does not grant', () => {
    const snapshot = narrow();
    render(<ConsoleMenu selected="home" onSelect={() => {}} visible={visible(snapshot)} />);

    expect(screen.getByText('首页')).toBeTruthy();
    expect(screen.getByText('脚本库')).toBeTruthy();
    expect(screen.getByText('SSH 资产')).toBeTruthy();
    // The withheld pages are absent, not disabled.
    expect(screen.queryByText('Agent 节点')).toBeNull();
    expect(screen.queryByText('构建任务')).toBeNull();
    expect(screen.queryByText('审计与运维')).toBeNull();
    expect(screen.queryByText('租户与成员')).toBeNull();
    // platformAdmin is false, so the system page is absent too.
    expect(screen.queryByText('系统设置')).toBeNull();
    expect(screen.queryByText('我的账号')).toBeNull();
  });

  it('grants the system page to a platform administrator and registries to its action', () => {
    const snapshot = narrow({
      platformAdmin: true,
      actions: ['READ_SCRIPTS', 'MANAGE_DOCKER_REGISTRY'],
      menus: ['home', 'scripts', 'assets', 'registries', 'me'],
    });
    render(<ConsoleMenu selected="home" onSelect={() => {}} visible={visible(snapshot)} />);

    expect(screen.getByText('系统设置')).toBeTruthy();
    expect(screen.getByText('镜像仓库')).toBeTruthy();
    // The account entry no longer lives in the menu - it is pinned to the rail's bottom band.
  });
});

function GateProbe() {
  const permissions = usePermissions();
  return (
    <div>
      <span data-testid="menu">{String(permissions.canMenu('scripts'))}</span>
      <span data-testid="button">{String(permissions.canButton('scripts.create'))}</span>
      <span data-testid="action">{String(permissions.can('READ_SCRIPTS'))}</span>
    </div>
  );
}

describe('the provider gate', () => {
  it('answers can/canButton/canMenu from the one snapshot', async () => {
    renderWith(narrow(), <GateProbe />);
    await waitFor(() => expect(screen.getByTestId('menu').textContent).toBe('true'));
    expect(screen.getByTestId('button').textContent).toBe('false');
    expect(screen.getByTestId('action').textContent).toBe('true');
  });
});
