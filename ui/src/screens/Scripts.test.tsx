// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

// biome-ignore-all lint/suspicious/noTemplateCurlyInString: the fixtures quote the script placeholder syntax
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, type Mock, vi } from 'vitest';
import type { Failure } from '../api/api';
import { ScriptsScreen } from './Scripts';
import type { Reporter } from '../components/FailureAlert';
import { FailureReporterProvider } from '../components/FailureReporter';
import { GrantAll } from '../test/permissions';

/**
 * Three facts the screen has to keep apart: a refused list is not an empty library, an edit carries the
 * snapshot the operator read, and a run sends exactly the two maps plus the timeout it collected. The list
 * is the roster; the writes live on the script's own page, so each case walks through the 详情 door.
 */

function answered(status: number, body: object): Response {
  return new Response(JSON.stringify(body), { status });
}

type Handler = (url: string, init?: RequestInit) => Promise<Response>;
let handler: Handler;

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

const SCRIPT = {
  id: 's-1',
  name: 'deploy',
  description: 'one deploy step',
  body: 'echo ${target}',
  kind: 'SHELL',
  defaultArgs: '',
  createdAtEpochMillis: Date.parse('2026-11-11T08:00:00Z'),
  createdBy: 'u-1',
  createdByName: 'Ann Admin',
  updatedAtEpochMillis: Date.parse('2026-11-11T09:00:00Z'),
  updatedBy: 'u-1',
  updatedByName: 'Ann Admin',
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

describe('the script library', () => {
  it('does not claim the tenant has no scripts when the read was refused', async () => {
    let reads = 0;
    handler = async (url) => {
      if (url === '/api/v1/scripts') {
        reads += 1;
        return answered(403, { error: 'principal may not READ_SCRIPTS', code: 'FORBIDDEN' });
      }
      if (url.startsWith('/api/v1/assets')) {
        return answered(200, {
          records: [
            {
              id: 'asset-1',
              name: 'deploy-key',
              host: 'git.example',
              port: 22,
              username: 'deploy',
              authType: 'PASSWORD',
              hostKeyFingerprint: null,
              remark: null,
              createdAtEpochMillis: 0,
              updatedAtEpochMillis: 0,
            },
          ],
          total: 1,
          size: 20,
          current: 1,
          pages: 1,
        });
      }
      return answered(404, {});
    };
    const { report, slots } = reporter();

    render(
      <FailureReporterProvider report={report}>
        <ScriptsScreen />
      </FailureReporterProvider>,
    );

    await screen.findByText('没读到脚本列表');
    expect(screen.queryByText('这个租户还没有脚本')).toBeNull();
    // The refusal sits beside the library; the shell is only told about decisions it must act on.
    expect(screen.getByText('权限不足')).toBeTruthy();
    expect(slots.get('script-list')?.mock.calls.at(-1)?.[0]).toBeNull();

    const before = reads;
    await userEvent.setup().click(screen.getByRole('button', { name: /重\s*试/ }));
    await waitFor(() => expect(reads).toBeGreaterThan(before));
  });

  it('sends the updatedAt it read as the optimistic snapshot on an edit', async () => {
    let putBody: string | null = null;
    handler = async (url, init) => {
      if (url === '/api/v1/scripts') {
        return answered(200, { records: [SCRIPT], truncated: false });
      }
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/scripts/s-1' && init?.method === 'PUT') {
        putBody = String(init.body);
        return answered(200, { ...SCRIPT, name: 'deploy-2' });
      }
      if (url.startsWith('/api/v1/assets')) {
        return answered(200, {
          records: [
            {
              id: 'asset-1',
              name: 'deploy-key',
              host: 'git.example',
              port: 22,
              username: 'deploy',
              authType: 'PASSWORD',
              hostKeyFingerprint: null,
              remark: null,
              createdAtEpochMillis: 0,
              updatedAtEpochMillis: 0,
            },
          ],
          total: 1,
          size: 20,
          current: 1,
          pages: 1,
        });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <ScriptsScreen />
        </FailureReporterProvider>
      </GrantAll>,
    );
    await screen.findByText('deploy');
    await userEvent.setup().click(screen.getByRole('button', { name: /详\s*情/ }));
    await screen.findByRole('button', { name: /返\s*回\s*脚\s*本\s*库/ });

    await userEvent.setup().click(screen.getByRole('button', { name: /编\s*辑/ }));
    const name = screen.getByLabelText('名称');
    await userEvent.setup().clear(name);
    await userEvent.setup().type(name, 'deploy-2');
    await userEvent.setup().click(screen.getByRole('button', { name: /保\s*存/ }));

    await waitFor(() => expect(putBody).not.toBeNull());
    expect(JSON.parse(putBody ?? '{}')).toMatchObject({
      name: 'deploy-2',
      body: 'echo ${target}',
      kind: 'SHELL',
      expectedUpdatedAtEpochMillis: SCRIPT.updatedAtEpochMillis,
    });
  });

  it('keeps an ARGV body and its kind when the edit is saved', async () => {
    const argvScript = { ...SCRIPT, kind: 'ARGV', body: 'systemctl\nrestart\n${service}' };
    let putBody: string | null = null;
    handler = async (url, init) => {
      if (url === '/api/v1/scripts') {
        return answered(200, { records: [argvScript], truncated: false });
      }
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/scripts/s-1' && init?.method === 'PUT') {
        putBody = String(init.body);
        return answered(200, argvScript);
      }
      if (url.startsWith('/api/v1/assets')) {
        return answered(200, {
          records: [
            {
              id: 'asset-1',
              name: 'deploy-key',
              host: 'git.example',
              port: 22,
              username: 'deploy',
              authType: 'PASSWORD',
              hostKeyFingerprint: null,
              remark: null,
              createdAtEpochMillis: 0,
              updatedAtEpochMillis: 0,
            },
          ],
          total: 1,
          size: 20,
          current: 1,
          pages: 1,
        });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <ScriptsScreen />
        </FailureReporterProvider>
      </GrantAll>,
    );
    await screen.findByText('deploy');
    // The roster renders the kind through EnumTag (`enum.scriptKind.*`), while the chart's data table still
    // spells the raw backend key - so the translated label is the roster's own.
    expect(screen.getByText('ARGV 参数')).toBeTruthy();

    await userEvent.setup().click(screen.getByRole('button', { name: /详\s*情/ }));
    await screen.findByRole('button', { name: /返\s*回\s*脚\s*本\s*库/ });
    await userEvent.setup().click(screen.getByRole('button', { name: /编\s*辑/ }));
    await userEvent.setup().click(screen.getByRole('button', { name: /保\s*存/ }));

    await waitFor(() => expect(putBody).not.toBeNull());
    expect(JSON.parse(putBody ?? '{}')).toMatchObject({
      kind: 'ARGV',
      body: 'systemctl\nrestart\n${service}',
    });
  });

  it('opens a script run directly from its history deep link', async () => {
    window.location.hash = '#/scripts/s-1/history/run-1';
    handler = async (url) => {
      if (url === '/api/v1/scripts' || url.startsWith('/api/v1/scripts?'))
        return answered(200, { records: [SCRIPT], total: 1, size: 20, current: 1, pages: 1 });
      if (url === '/api/v1/scripts/s-1') return answered(200, SCRIPT);
      if (url.startsWith('/api/v1/scripts/s-1/runs?'))
        return answered(200, {
          records: [
            {
              id: 'run-1',
              agentId: 'ag-1',
              commandId: 'cmd-deep',
              actor: 'u-1',
              startedAtEpochMillis: 1_700_000_000_000,
              exitCode: 0,
              status: 'COMPLETED',
            },
          ],
          total: 1,
          size: 20,
          current: 1,
          pages: 1,
        });
      if (url.startsWith('/api/v1/scripts/s-1/runs/run-1?'))
        return answered(200, {
          runId: 'run-1',
          agentId: 'ag-1',
          commandId: 'cmd-deep',
          scriptId: 's-1',
          status: 'SUCCEEDED',
          failureReason: null,
          exitCode: 0,
          stdoutSha256: 'abc123',
          stdoutBytes: 12,
          stderrSha256: 'def456',
          stderrBytes: 0,
          truncated: false,
          outputIncomplete: false,
          environmentDropped: false,
          policyId: null,
          cwdRootId: null,
          cwdRelative: null,
          envNames: [],
          envSha256: null,
          refusalCode: null,
          refusalField: null,
          createdAtEpochMillis: 1_700_000_000_000,
          startedAtEpochMillis: 1_700_000_000_000,
          finishedAtEpochMillis: 1_700_000_001_000,
          events: [],
        });
      if (url.startsWith('/api/v1/assets')) {
        return answered(200, {
          records: [
            {
              id: 'asset-1',
              name: 'deploy-key',
              host: 'git.example',
              port: 22,
              username: 'deploy',
              authType: 'PASSWORD',
              hostKeyFingerprint: null,
              remark: null,
              createdAtEpochMillis: 0,
              updatedAtEpochMillis: 0,
            },
          ],
          total: 1,
          size: 20,
          current: 1,
          pages: 1,
        });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <ScriptsScreen />
        </FailureReporterProvider>
      </GrantAll>,
    );

    await screen.findByText('deploy');
    await screen.findByRole('tab', { name: /历\s*史/ });
    expect(await screen.findByText('cmd-deep')).toBeTruthy();
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('cmd-deep')).toBeTruthy();
    expect(within(dialog).getByText('SUCCEEDED')).toBeTruthy();
    expect(window.location.hash).toBe('#/scripts/s-1/history/run-1');
  });

  it('sends the machine, both maps and the timeout from the run tab', async () => {
    let runBody: string | null = null;
    handler = async (url, init) => {
      if (url === '/api/v1/scripts') {
        return answered(200, { records: [SCRIPT], truncated: false });
      }
      if (url === '/api/v1/scripts/s-1' && init?.method === 'PUT') {
        return answered(200, SCRIPT);
      }
      if (url === '/api/v1/agents') {
        return answered(200, { records: [AGENT], truncated: false });
      }
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/scripts/s-1/run' && init?.method === 'POST') {
        runBody = String(init.body);
        return answered(202, { runId: 'run-1' });
      }
      if (url.startsWith('/api/v1/scripts/s-1/runs/run-1')) {
        return answered(200, {
          runId: 'run-1',
          agentId: 'ag-1',
          commandId: 'cmd-1',
          scriptId: 's-1',
          status: 'SUCCEEDED',
          failureReason: null,
          exitCode: 0,
          stdoutSha256: 'abc123',
          stdoutBytes: 12,
          stderrSha256: 'def456',
          stderrBytes: 0,
          truncated: false,
          outputIncomplete: false,
          environmentDropped: false,
          policyId: null,
          cwdRootId: null,
          cwdRelative: null,
          envNames: [],
          envSha256: null,
          refusalCode: null,
          refusalField: null,
          createdAtEpochMillis: Date.parse('2026-11-11T09:30:00Z'),
          startedAtEpochMillis: Date.parse('2026-11-11T09:30:00Z'),
          finishedAtEpochMillis: Date.parse('2026-11-11T09:30:01Z'),
          events: [],
        });
      }
      if (url.startsWith('/api/v1/assets')) {
        return answered(200, {
          records: [
            {
              id: 'asset-1',
              name: 'deploy-key',
              host: 'git.example',
              port: 22,
              username: 'deploy',
              authType: 'PASSWORD',
              hostKeyFingerprint: null,
              remark: null,
              createdAtEpochMillis: 0,
              updatedAtEpochMillis: 0,
            },
          ],
          total: 1,
          size: 20,
          current: 1,
          pages: 1,
        });
      }
      return answered(404, {});
    };
    const { report } = reporter();

    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <ScriptsScreen />
        </FailureReporterProvider>
      </GrantAll>,
    );
    await screen.findByText('deploy');
    await userEvent.setup().click(screen.getByRole('button', { name: /详\s*情/ }));
    await screen.findByRole('button', { name: /返\s*回\s*脚\s*本\s*库/ });

    await userEvent.setup().click(screen.getByRole('tab', { name: /运\s*行/ }));
    // The target is an explicit choice: the form starts with no machine selected, so the machine is
    // picked from the dropdown rather than arriving pre-selected.
    const picker = await screen.findByRole('combobox', { name: '选一台机器' });
    // rc-select opens on mousedown on its selector; a plain click on the inner input does not.
    fireEvent.mouseDown(picker.closest('.ant-select-selector') ?? picker);
    const agentOptions = await waitFor(() => {
      const element = document.querySelector('.ant-select-dropdown');
      expect(element).not.toBeNull();
      return element as HTMLElement;
    });
    fireEvent.click(within(agentOptions).getByTitle('edge-1'));

    await userEvent.setup().type(screen.getByPlaceholderText('例如 target=api-1'), 'target=api-1');
    await userEvent.setup().click(screen.getByRole('button', { name: /添加密钥引用/ }));
    await userEvent.setup().type(screen.getByRole('textbox', { name: '占位名' }), 'token');
    const assetPicker = screen.getByRole('combobox', { name: '选择口令资产' });
    fireEvent.mouseDown(assetPicker.closest('.ant-select-selector') ?? assetPicker);
    fireEvent.click(await screen.findByText('deploy-key'));
    await userEvent.setup().click(screen.getByRole('button', { name: /执\s*行\s*脚\s*本/ }));

    await screen.findByText('已成功');
    await screen.findByText('abc123');
    expect(JSON.parse(runBody ?? '{}')).toMatchObject({
      agentId: 'ag-1',
      variables: { target: 'api-1' },
      secretRefs: { token: 'asset-1' },
      timeoutMillis: 60_000,
    });
  });

  it('keeps a refused create open with the body and a local failure', async () => {
    handler = async (url, init) => {
      if (url === '/api/v1/scripts' && (init?.method ?? 'GET') === 'GET') {
        return answered(200, { records: [], total: 0, size: 20, current: 1, pages: 0 });
      }
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 't1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/scripts' && init?.method === 'POST') {
        return answered(409, { error: 'name taken', code: 'NAME_TAKEN' });
      }
      if (url.startsWith('/api/v1/assets')) {
        return answered(200, {
          records: [
            {
              id: 'asset-1',
              name: 'deploy-key',
              host: 'git.example',
              port: 22,
              username: 'deploy',
              authType: 'PASSWORD',
              hostKeyFingerprint: null,
              remark: null,
              createdAtEpochMillis: 0,
              updatedAtEpochMillis: 0,
            },
          ],
          total: 1,
          size: 20,
          current: 1,
          pages: 1,
        });
      }
      return answered(404, {});
    };
    const { report, slots } = reporter();
    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <ScriptsScreen />
        </FailureReporterProvider>
      </GrantAll>,
    );
    await screen.findByText(/这个租户还没有脚本/);
    const user = userEvent.setup();
    await user.click(screen.getByRole('button', { name: /新建脚本/ }));
    const dialog = await screen.findByRole('dialog');
    await user.type(within(dialog).getByLabelText('名称'), 'deploy');
    await user.type(within(dialog).getByLabelText('正文'), 'echo hello');
    await user.click(within(dialog).getByRole('button', { name: /保\s*存/ }));

    expect(
      await within(dialog).findByText('这个名字已经被占用了（机器、脚本或账号）'),
    ).toBeTruthy();
    expect(screen.getByDisplayValue('echo hello')).toBeTruthy();
    expect(screen.getByRole('dialog')).toBeTruthy();
    expect(slots.get('script-write')?.mock.calls.every(([answer]) => answer === null)).toBe(true);
  });

  it('asks before discarding a dirty create drawer but not an untouched one', async () => {
    handler = async (url) => {
      if (url === '/api/v1/scripts') {
        return answered(200, { records: [], total: 0, size: 20, current: 1, pages: 0 });
      }
      if (url.startsWith('/api/v1/assets')) {
        return answered(200, {
          records: [
            {
              id: 'asset-1',
              name: 'deploy-key',
              host: 'git.example',
              port: 22,
              username: 'deploy',
              authType: 'PASSWORD',
              hostKeyFingerprint: null,
              remark: null,
              createdAtEpochMillis: 0,
              updatedAtEpochMillis: 0,
            },
          ],
          total: 1,
          size: 20,
          current: 1,
          pages: 1,
        });
      }
      return answered(404, {});
    };
    const { report } = reporter();
    render(
      <GrantAll>
        <FailureReporterProvider report={report}>
          <ScriptsScreen />
        </FailureReporterProvider>
      </GrantAll>,
    );
    await screen.findByText(/这个租户还没有脚本/);
    const user = userEvent.setup();
    await user.click(screen.getByRole('button', { name: /新建脚本/ }));
    let dialog = await screen.findByRole('dialog');
    await user.click(within(dialog).getByRole('button', { name: /取\s*消/ }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());

    await user.click(screen.getByRole('button', { name: /新建脚本/ }));
    dialog = await screen.findByRole('dialog');
    await user.type(within(dialog).getByLabelText('名称'), 'deploy');
    await user.click(within(dialog).getByRole('button', { name: /取\s*消/ }));
    expect((await screen.findAllByText('这份编辑还没有保存')).length).toBeGreaterThan(0);
    await user.click(await screen.findByRole('button', { name: '再想想' }));
    expect(screen.getByDisplayValue('deploy')).toBeTruthy();
  });
});
