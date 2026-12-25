// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render as rtlRender, screen, waitFor, within } from '@testing-library/react';
import type { ReactNode } from 'react';
import { GrantAll } from '../test/permissions';

// Production wraps every screen in a PermissionProvider; the fallback fails closed, so a bare render
// supplies the whole surface here to let gated buttons appear (see src/test/permissions.tsx).
const render = (ui: ReactNode) => rtlRender(<GrantAll>{ui}</GrantAll>);
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, type Mock, vi } from 'vitest';
import type { Failure } from '../api/api';
import type { Reporter } from '../components/FailureAlert';
import { FailureReporterProvider } from '../components/FailureReporter';
import { BuildsScreen } from './Builds';

/**
 * The build console's own layer: a refused read is not an empty tenant, a configuration's artifact paths are
 * the lines the operator typed, and a container run carries the push switch into the same 202 shape. The
 * repository credentials and the configurations are two objects now, so a case that touches a configuration
 * walks through its 详情 door.
 */

function answered(status: number, body: object): Response {
  return new Response(JSON.stringify(body), { status });
}

type Handler = (url: string, init?: RequestInit) => Promise<Response>;
let handler: Handler;

/** The wire shape every paged list answers. */
const page = <T,>(rows: T[]) => ({
  records: rows,
  total: rows.length,
  size: 20,
  current: 1,
  pages: rows.length === 0 ? 0 : 1,
});

beforeEach(() => {
  handler = async () => answered(404, {});
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: RequestInit) => handler(url, init)),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  // The hash is the router's state and jsdom keeps it across a file; a test that navigates would
  // otherwise leave the next one already inside a detail page.
  window.location.hash = '';
});

function reporter() {
  const slots = new Map<string, Mock<(answer: Failure | null) => void>>();
  const report: Reporter = (owner: string) => {
    let write = slots.get(owner);
    if (write === undefined) {
      write = vi.fn<(answer: Failure | null) => void>();
      slots.set(owner, write);
    }
    return write;
  };
  return { report, slots };
}

const REPOSITORY = {
  id: 'repo-1',
  kind: 'GIT' as const,
  url: 'https://git.example.com/acme/widget.git',
  svnUrl: null,
  username: 'ops',
  svnUsername: null,
  svnTrustAnchor: null,
  svnDepth: null,
  createdBy: 'u-1',
  createdByName: 'Ann Admin',
  createdAtEpochMillis: Date.parse('2026-11-11T08:00:00Z'),
};

const SVN_REPOSITORY = {
  id: 'repo-svn',
  kind: 'SVN' as const,
  url: null,
  svnUrl: 'svn://svn.example.com/acme/trunk',
  username: null,
  svnUsername: 'svn-ops',
  svnTrustAnchor: '-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----\n',
  svnDepth: 'infinity' as const,
  createdBy: 'u-1',
  createdByName: 'Ann Admin',
  createdAtEpochMillis: Date.parse('2026-11-11T08:00:00Z'),
};

const SHELL_CONFIG = {
  id: 'cfg-1',
  name: 'widget',
  type: 'SHELL',
  repositoryId: 'repo-1',
  branch: 'main',
  buildCommand: 'mvn -B package',
  dockerfile: null,
  imageTag: null,
  artifactPaths: ['target/app.jar'],
  retentionDays: 14,
  scheduleCron: null,
  newCommitOnly: false,
  updatedAtEpochMillis: 1_700_000_000_000,
};

const DOCKER_CONFIG = {
  ...SHELL_CONFIG,
  id: 'cfg-2',
  name: 'widget-image',
  type: 'DOCKER',
  buildCommand: null,
  dockerfile: 'Dockerfile',
  imageTag: 'registry.example.com/team/widget:1.2',
};

const SVN_CONFIG = {
  ...SHELL_CONFIG,
  id: 'cfg-svn',
  name: 'svn-widget',
  repositoryId: 'repo-svn',
  branch: 'HEAD',
};

const RUN_ROW = {
  id: 'run-1',
  buildNo: 7,
  status: 'RUNNING',
  exitCode: null,
  failureReason: null,
  commitSha: '0123456789abcdef0123456789abcdef01234567',
  sourceRevision: null,
  runnerId: 'runner-1',
  requestedBy: 'u-1',
  requestedAtEpochMillis: 1_700_000_000_000,
  startedAtEpochMillis: 1_700_000_001_000,
  finishedAtEpochMillis: null,
};

const RUN_VIEW = {
  ...RUN_ROW,
  configId: 'cfg-2',
  logTruncated: false,
  chunks: [{ sequence: 1, stream: 'STDOUT', text: 'step one\n' }],
};

const SUCCEEDED_ROW = {
  ...RUN_ROW,
  id: 'run-2',
  buildNo: 8,
  status: 'SUCCEEDED',
  exitCode: 0,
  finishedAtEpochMillis: 1_700_000_002_000,
};

const SUCCEEDED_VIEW = {
  ...SUCCEEDED_ROW,
  configId: 'cfg-1',
  logTruncated: false,
  chunks: [],
};

const SVN_RUN_ROW = {
  ...SUCCEEDED_ROW,
  id: 'run-svn',
  buildNo: 9,
  commitSha: null,
  sourceRevision: '42',
};

const AGENT = {
  id: 'ag-1',
  name: 'edge-1',
  publicKeyFingerprint: 'SHA-256:00key',
  agentVersion: '1.0.0',
  enrolledAtEpochMillis: Date.parse('2026-11-11T08:00:00Z'),
  lastSeenAtEpochMillis: Date.parse('2026-11-11T09:00:00Z'),
  revokedAtEpochMillis: null as string | null,
  versionMatches: true,
};

const SCRIPT = {
  id: 's-1',
  name: 'deploy',
  description: '',
  body: 'echo ok',
  kind: 'SHELL',
  defaultArgs: '',
  createdAtEpochMillis: Date.parse('2026-11-11T08:00:00Z'),
  createdBy: 'u-1',
  createdByName: 'Ann Admin',
  updatedAtEpochMillis: Date.parse('2026-11-11T09:00:00Z'),
  updatedBy: 'u-1',
  updatedByName: 'Ann Admin',
};

const RELEASE_VIEW = {
  id: 'rel-1',
  configId: 'cfg-1',
  runId: 'run-2',
  status: 'SUCCEEDED',
  targetCount: 1,
  succeededCount: 1,
  failedCount: 0,
  preScriptId: null,
  postScriptId: null,
  requestedBy: 'u-1',
  requestedAtEpochMillis: 1_700_000_000_000,
  finishedAtEpochMillis: 1_700_000_005_000,
  artifactCount: 1,
  artifactBytes: 4_096,
  failureReason: null,
  failureDetail: null,
  targets: [
    {
      id: 'rt-1',
      agentId: 'ag-1',
      rootId: 'files',
      targetPath: 'apps/widget',
      replaceExisting: false,
      status: 'SUCCEEDED',
      artifactCount: 1,
      artifactBytes: 4_096,
      startedAtEpochMillis: 1_700_000_000_000,
      finishedAtEpochMillis: 1_700_000_005_000,
      failureReason: null,
      failureDetail: null,
    },
  ],
};

const csrf = async (url: string): Promise<Response | null> =>
  url === '/api/v1/csrf' ? answered(200, { token: 't1', headerName: 'X-CSRF' }) : null;

describe('the build screen', () => {
  it('does not claim the tenant has no configurations when the read was refused', async () => {
    handler = async (url) => {
      if (url === '/api/v1/git-repositories') {
        return answered(200, page([]));
      }
      if (url === '/api/v1/build-configs') {
        return answered(403, { error: 'principal may not READ_BUILDS', code: 'FORBIDDEN' });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <BuildsScreen />
      </FailureReporterProvider>,
    );

    await screen.findByText('没读到构建配置');
    expect(screen.queryByText('这个租户还没有构建配置')).toBeNull();
    expect(screen.getByText('权限不足')).toBeTruthy();
    expect(screen.getByText('这个账号在当前租户里做不了这件事')).toBeTruthy();
    expect(screen.getByRole('button', { name: /重\s*试/ })).toBeTruthy();
  });

  it('creates a configuration with the artifact paths parsed one per line', async () => {
    let postBody: string | null = null;
    handler = async (url, init) => {
      const key = await csrf(url);
      if (key !== null) {
        return key;
      }
      if (url === '/api/v1/git-repositories') {
        return answered(200, page([REPOSITORY]));
      }
      if (url === '/api/v1/build-configs' && init?.method === 'POST') {
        postBody = String(init.body);
        return answered(201, SHELL_CONFIG);
      }
      if (url === '/api/v1/build-configs') {
        return answered(200, page([]));
      }
      return answered(404, {});
    };
    const { report } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <BuildsScreen />
      </FailureReporterProvider>,
    );
    await screen.findByRole('button', { name: /新建配置/ });

    await user.click(screen.getByRole('button', { name: /新建配置/ }));
    await user.type(screen.getByLabelText('名称'), 'widget');
    await user.clear(screen.getByLabelText('构建命令'));
    await user.type(screen.getByLabelText('构建命令'), 'mvn -B package');
    await user.type(screen.getByLabelText('产物路径'), 'target/app.jar{enter}dist{enter}');
    await user.click(screen.getByRole('button', { name: /保\s*存/ }));

    await waitFor(() => expect(postBody).not.toBeNull());
    expect(JSON.parse(postBody ?? '{}')).toMatchObject({
      name: 'widget',
      repositoryId: 'repo-1',
      branch: 'main',
      type: 'SHELL',
      buildCommand: 'mvn -B package',
      artifactPaths: ['target/app.jar', 'dist'],
      retentionDays: 14,
    });
  });

  it('carries the push switch into a container run and opens its transcript', async () => {
    let runBody: string | null = null;
    const seen: string[] = [];
    handler = async (url, init) => {
      seen.push(`${init?.method ?? 'GET'} ${url}`);
      const key = await csrf(url);
      if (key !== null) {
        return key;
      }
      if (url === '/api/v1/git-repositories') {
        return answered(200, page([REPOSITORY]));
      }
      if (url === '/api/v1/build-configs') {
        return answered(200, page([DOCKER_CONFIG]));
      }
      if (url === '/api/v1/build-configs/cfg-2/runs' && init?.method === 'POST') {
        runBody = String(init.body);
        return answered(202, { runId: 'run-1' });
      }
      if (url === '/api/v1/build-configs/cfg-2/runs') {
        return answered(200, page([RUN_ROW]));
      }
      if (url.startsWith('/api/v1/build-configs/cfg-2/runs/run-1?after=0')) {
        return answered(200, RUN_VIEW);
      }
      if (url.startsWith('/api/v1/build-configs/cfg-2/runs/run-1?after=1')) {
        return answered(200, {
          ...RUN_VIEW,
          chunks: [{ sequence: 2, stream: 'STDOUT', text: 'step two\n' }],
        });
      }
      return answered(404, {});
    };
    const { report } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <BuildsScreen />
      </FailureReporterProvider>,
    );
    await screen.findByText('widget-image');

    await user.click(screen.getByRole('button', { name: /详\s*情/ }));
    await screen.findByRole('button', { name: /返\s*回\s*构\s*建\s*列\s*表/ });
    const runButton = screen.getAllByRole('button', { name: /^构\s*建$/ })[0];
    if (runButton === undefined) {
      throw new Error('the config page has no run button');
    }
    await user.click(runButton);

    const dialog = await screen.findByRole('dialog');
    await user.click(within(dialog).getByRole('switch'));
    await user.click(within(dialog).getByRole('button', { name: /构\s*建/ }));

    await waitFor(() => expect(runBody).not.toBeNull());
    expect(JSON.parse(runBody ?? '{}')).toEqual({ push: true });

    // The run tab opens on the run the start just created, with its transcript on top.
    await screen.findByText(/step one/);
    await waitFor(() => expect(screen.getByText(/step two/)).toBeTruthy(), { timeout: 4_000 });
    expect(seen).toContain('GET /api/v1/build-configs/cfg-2/runs/run-1?after=1&limit=500');
  });

  it('releases a succeeded run to the selected machine and polls its terminal', async () => {
    let releaseBody: string | null = null;
    handler = async (url, init) => {
      const key = await csrf(url);
      if (key !== null) {
        return key;
      }
      if (url === '/api/v1/git-repositories') {
        return answered(200, page([REPOSITORY]));
      }
      if (url === '/api/v1/build-configs') {
        return answered(200, page([SHELL_CONFIG]));
      }
      if (url === '/api/v1/build-configs/cfg-1/releases') {
        return answered(200, page([RELEASE_VIEW]));
      }
      if (url === '/api/v1/build-configs/cfg-1/runs?current=1&size=200') {
        return answered(200, page([SUCCEEDED_ROW]));
      }
      if (url === '/api/v1/build-configs/cfg-1/runs') {
        return answered(200, page([SUCCEEDED_ROW]));
      }
      if (url.startsWith('/api/v1/build-configs/cfg-1/runs/run-2?after=0')) {
        return answered(200, SUCCEEDED_VIEW);
      }
      if (url === '/api/v1/agents') {
        return answered(200, { records: [AGENT], truncated: false, total: 1 });
      }
      if (url === '/api/v1/scripts') {
        return answered(200, { records: [SCRIPT], truncated: false, total: 1 });
      }
      if (url === '/api/v1/build-configs/cfg-1/runs/run-2/releases' && init?.method === 'POST') {
        releaseBody = String(init.body);
        return answered(202, { releaseId: 'rel-1' });
      }
      if (url === '/api/v1/build-configs/cfg-1/runs/run-2/releases/rel-1') {
        return answered(200, RELEASE_VIEW);
      }
      return answered(404, {});
    };
    const { report } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <BuildsScreen />
      </FailureReporterProvider>,
    );
    await screen.findByText('widget');

    await user.click(screen.getByRole('button', { name: /详\s*情/ }));
    await screen.findByRole('button', { name: /返\s*回\s*构\s*建\s*列\s*表/ });
    await user.click(screen.getByRole('tab', { name: /发\s*布/ }));
    await user.click(screen.getByRole('button', { name: /发\s*起\s*发\s*布/ }));

    const picker = await screen.findByRole('dialog');
    await user.click(within(picker).getByRole('button', { name: /选\s*择/ }));

    const dialog = (await screen.findByText('发布 #8 的产物')).closest('.ant-modal') as HTMLElement;
    await user.type(within(dialog).getByLabelText('目标目录（根内，需已存在）'), 'apps/widget');
    await user.click(within(dialog).getByRole('button', { name: /开始发布/ }));

    await waitFor(() => expect(releaseBody).not.toBeNull());
    expect(JSON.parse(releaseBody ?? '{}')).toMatchObject({
      targets: [
        {
          targetAgentId: 'ag-1',
          rootId: 'files',
          path: 'apps/widget',
          replaceExisting: false,
        },
      ],
    });
    await waitFor(() => expect(within(dialog).getAllByText('已发布').length).toBeGreaterThan(0));
    expect(within(dialog).getAllByText('1').length).toBeGreaterThan(0);
  });

  it('records an SVN row with the fields of its own protocol', async () => {
    let postBody: string | null = null;
    handler = async (url, init) => {
      const key = await csrf(url);
      if (key !== null) {
        return key;
      }
      if (url === '/api/v1/git-repositories' && init?.method === 'POST') {
        postBody = String(init.body);
        return answered(201, SVN_REPOSITORY);
      }
      if (url === '/api/v1/git-repositories') {
        return answered(200, page([]));
      }
      if (url === '/api/v1/build-configs') {
        return answered(200, page([]));
      }
      return answered(404, {});
    };
    const { report } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <BuildsScreen />
      </FailureReporterProvider>,
    );
    await user.click(await screen.findByRole('tab', { name: /仓\s*库\s*凭\s*据/ }));
    await user.click(await screen.findByRole('button', { name: /新建仓库/ }));

    await user.click(screen.getByRole('radio', { name: 'SVN' }));
    await user.type(screen.getByLabelText('SVN 地址'), 'svn://svn.example.com/acme/trunk');
    await user.type(screen.getByLabelText('SVN 用户名'), 'svn-ops');
    await user.type(screen.getByLabelText('口令'), 's3cret');
    await user.type(screen.getByLabelText('证书信任锚'), 'trust-anchor');
    await user.click(screen.getByRole('button', { name: /保\s*存/ }));

    await waitFor(() => expect(postBody).not.toBeNull());
    expect(JSON.parse(postBody ?? '{}')).toEqual({
      kind: 'SVN',
      svnUrl: 'svn://svn.example.com/acme/trunk',
      svnUsername: 'svn-ops',
      svnTrustAnchor: 'trust-anchor',
      svnDepth: 'infinity',
      password: 's3cret',
    });
  });

  it('defaults an SVN configuration to HEAD and offers no container type', async () => {
    let postBody: string | null = null;
    handler = async (url, init) => {
      const key = await csrf(url);
      if (key !== null) {
        return key;
      }
      if (url === '/api/v1/git-repositories') {
        return answered(200, page([SVN_REPOSITORY]));
      }
      if (url === '/api/v1/build-configs' && init?.method === 'POST') {
        postBody = String(init.body);
        return answered(201, SVN_CONFIG);
      }
      if (url === '/api/v1/build-configs') {
        return answered(200, page([]));
      }
      return answered(404, {});
    };
    const { report } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <BuildsScreen />
      </FailureReporterProvider>,
    );
    await screen.findByRole('button', { name: /新建配置/ });
    await user.click(screen.getByRole('button', { name: /新建配置/ }));

    const revision = screen.getByLabelText('修订/引用') as HTMLInputElement;
    expect(revision.value).toBe('HEAD');
    expect(screen.queryByLabelText('容器')).toBeNull();

    await user.type(screen.getByLabelText('名称'), 'svn-widget');
    await user.type(screen.getByLabelText('构建命令'), 'mvn -B package');
    await user.type(screen.getByLabelText('产物路径'), 'target/app.jar{enter}');
    await user.click(screen.getByRole('button', { name: /保\s*存/ }));

    await waitFor(() => expect(postBody).not.toBeNull());
    expect(JSON.parse(postBody ?? '{}')).toMatchObject({
      name: 'svn-widget',
      repositoryId: 'repo-svn',
      branch: 'HEAD',
      type: 'SHELL',
    });
  });

  it('opens a build run directly from its deep link', async () => {
    window.location.hash = '#/builds/configs/cfg-1/runs/run-2';
    handler = async (url) => {
      if (url.startsWith('/api/v1/git-repositories')) return answered(200, page([REPOSITORY]));
      if (url === '/api/v1/build-configs') return answered(200, page([SHELL_CONFIG]));
      if (url === '/api/v1/build-configs/cfg-1') return answered(200, SHELL_CONFIG);
      if (url.startsWith('/api/v1/build-configs/cfg-1/runs?'))
        return answered(200, page([SUCCEEDED_ROW]));
      if (url.startsWith('/api/v1/build-configs/cfg-1/runs/run-2?'))
        return answered(200, SUCCEEDED_VIEW);
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <BuildsScreen />
      </FailureReporterProvider>,
    );

    await screen.findByText('widget');
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('构建 #8 · SUCCEEDED')).toBeTruthy();
    expect(window.location.hash).toBe('#/builds/configs/cfg-1/runs/run-2');
  });

  it('opens a release batch directly from its deep link', async () => {
    window.location.hash = '#/builds/configs/cfg-1/release/rel-1';
    handler = async (url) => {
      if (url.startsWith('/api/v1/git-repositories')) return answered(200, page([REPOSITORY]));
      if (url === '/api/v1/build-configs') return answered(200, page([SHELL_CONFIG]));
      if (url === '/api/v1/build-configs/cfg-1') return answered(200, SHELL_CONFIG);
      if (url.startsWith('/api/v1/build-configs/cfg-1/releases?'))
        return answered(200, page([RELEASE_VIEW]));
      if (url.startsWith('/api/v1/build-configs/cfg-1/runs?'))
        return answered(200, page([SUCCEEDED_ROW]));
      if (url.startsWith('/api/v1/agents?')) return answered(200, page([AGENT]));
      if (url.includes('/releases/rel-1/steps?')) return answered(200, []);
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <BuildsScreen />
      </FailureReporterProvider>,
    );

    expect(await screen.findByRole('dialog')).toBeTruthy();
    expect(window.location.hash).toBe('#/builds/configs/cfg-1/release/rel-1');
  });

  it('shows the SVN revision in the run history', async () => {
    handler = async (url) => {
      const key = await csrf(url);
      if (key !== null) {
        return key;
      }
      if (url === '/api/v1/git-repositories') {
        return answered(200, page([SVN_REPOSITORY]));
      }
      if (url === '/api/v1/build-configs') {
        return answered(200, page([SVN_CONFIG]));
      }
      if (url === '/api/v1/build-configs/cfg-svn/runs') {
        return answered(200, page([SVN_RUN_ROW]));
      }
      return answered(404, {});
    };
    const { report } = reporter();
    const user = userEvent.setup();

    render(
      <FailureReporterProvider report={report}>
        <BuildsScreen />
      </FailureReporterProvider>,
    );
    await screen.findByText('svn-widget');
    await user.click(screen.getByRole('button', { name: /详\s*情/ }));

    await screen.findByRole('columnheader', { name: '修订' });
    await screen.findByText('42');
  });
});
