// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { App as AntApp } from 'antd';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { PermissionView } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { PermissionProvider } from '../../permissions/PermissionProvider';
import { PERMISSIVE } from '../../test/permissions';
import { PipelineTemplates } from './PipelineTemplates';

const TEMPLATE = {
  id: 'template-1',
  name: 'release-template',
  description: 'ship safely',
  templateVersion: 1,
  createdAtEpochMillis: 1,
  updatedAtEpochMillis: 2,
  stages: [
    {
      stageKey: 'build-app',
      kind: 'BUILD',
      positionIndex: 0,
      configVersion: 1,
      config: { buildConfigId: 'config-1' },
      configJson: '{}',
      failurePolicy: 'STOP',
      runIf: 'ON_SUCCESS',
      timeoutSeconds: 2100,
      enabled: true,
      parallelGroup: null,
    },
  ],
};
const SHARED_TEMPLATE = {
  id: 'shared-template-1',
  name: 'shared-release',
  description: 'portable',
  templateVersion: 1,
  formatVersion: 2,
  maxParallelStages: 8,
  updatedAtEpochMillis: 3,
  shared: true,
};
const PORTABLE_TEMPLATE = {
  name: 'shared-release',
  description: 'portable',
  formatVersion: 2,
  maxParallelStages: 8,
  maxParallelInstances: 100,
  defaultFailurePolicy: 'STOP_PIPELINE',
  runTimeoutSeconds: 86400,
  parameters: [],
  concurrency: null,
  stages: [
    {
      stageKey: 'build',
      kind: 'BUILD',
      positionIndex: 0,
      configVersion: 1,
      config: { buildConfigId: '{{resource:build.buildConfigId}}' },
      failurePolicy: 'STOP_PIPELINE',
      runIf: 'ON_SUCCESS',
      timeoutSeconds: 2100,
      enabled: true,
      parallelGroup: null,
    },
  ],
};
let sharedMode = false;
let emptyMode = false;
const calls: { url: string; method: string; body?: string | undefined }[] = [];
const report: Reporter = () => vi.fn();

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

beforeEach(() => {
  calls.length = 0;
  sharedMode = false;
  emptyMode = false;
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string | URL, init?: RequestInit) => {
      const text = String(url);
      calls.push({
        url: text,
        method: init?.method ?? 'GET',
        body: init?.body as string | undefined,
      });
      if (url === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
      if (text.startsWith('/api/v1/build-configs?'))
        return json({
          records: [
            {
              id: 'config-9',
              name: 'widget-build',
              type: 'SHELL',
              repositoryId: 'repo-1',
              branch: 'main',
              buildCommand: 'make',
              dockerfile: null,
              imageTag: null,
              artifactPaths: ['dist'],
              retentionDays: 7,
              scheduleCron: null,
              newCommitOnly: false,
              updatedAtEpochMillis: 1,
            },
          ],
          total: 1,
          size: 200,
          current: 1,
          pages: 1,
        });
      if (
        text.startsWith('/api/v1/scripts?') ||
        text.startsWith('/api/v1/agents?') ||
        text.startsWith('/api/v1/alert-channels?') ||
        text.startsWith('/api/v1/assets?') ||
        text.startsWith('/api/v1/tenants/members?')
      ) {
        return json({ records: [], total: 0, size: 200, current: 1, pages: 0 });
      }
      if (text.startsWith('/api/v1/pipelines?'))
        return json({ records: [], total: 0, size: 200, current: 1, pages: 0 });
      if (text === '/api/v1/platform/tenants') return json([]);
      if (text.startsWith('/api/v1/pipeline-template-shares?'))
        return json({ records: [], total: 0, size: 10, current: 1, pages: 0 });
      if (text.startsWith('/api/v1/pipeline-templates?'))
        return json({
          records: emptyMode ? [] : [sharedMode ? SHARED_TEMPLATE : TEMPLATE],
          total: emptyMode ? 0 : 1,
          size: 10,
          current: 1,
          pages: 1,
        });
      if (text === '/api/v1/pipeline-templates/template-1') return json(TEMPLATE);
      if (text === '/api/v1/pipeline-templates/shared-template-1') return json(PORTABLE_TEMPLATE);
      if (text.endsWith('/instantiate')) return json({ id: 'pipeline-new' }, 201);
      if (text === '/api/v1/pipeline-templates' && init?.method === 'POST')
        return json(TEMPLATE, 201);
      return json(TEMPLATE);
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  document.querySelectorAll('.ant-modal-root, .ant-select-dropdown').forEach((el) => {
    el.remove();
  });
  vi.restoreAllMocks();
});

function renderTemplates(onOpenDefinition = vi.fn()) {
  const permissions: PermissionView = { ...PERMISSIVE, actions: PERMISSIVE.actions };
  render(
    <AntApp>
      <PermissionProvider tenant="t-1" loader={async () => permissions}>
        <FailureReporterProvider report={report}>
          <PipelineTemplates onBack={vi.fn()} onOpenDefinition={onOpenDefinition} />
        </FailureReporterProvider>
      </PermissionProvider>
    </AntApp>,
  );
  return onOpenDefinition;
}

describe('pipeline templates', () => {
  it('lists tenant templates and instantiates a fresh definition', async () => {
    const onOpenDefinition = renderTemplates();
    expect(await screen.findByText('release-template')).toBeTruthy();
    await userEvent.click(screen.getByRole('button', { name: '从模板创建流水线' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(dialog.querySelector('input') as HTMLInputElement, {
      target: { value: 'release-instance' },
    });
    await userEvent.click(
      dialog.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLElement,
    );
    await waitFor(() => expect(onOpenDefinition).toHaveBeenCalledWith('pipeline-new'));
    expect(calls.some((call) => call.url.endsWith('/instantiate') && call.method === 'POST')).toBe(
      true,
    );
  });

  it('binds every portable placeholder before instantiating a shared template', async () => {
    sharedMode = true;
    const onOpenDefinition = renderTemplates();
    expect(await screen.findByText('shared-release')).toBeTruthy();
    await userEvent.click(screen.getByRole('button', { name: '从模板创建流水线' }));
    const dialog = await screen.findByRole('dialog');
    const binding = await screen.findByLabelText('{{resource:build.buildConfigId}}');
    await userEvent.click(binding);
    await userEvent.click(await screen.findByRole('option', { name: /widget-build/ }));
    fireEvent.change(dialog.querySelector('input') as HTMLInputElement, {
      target: { value: 'shared-instance' },
    });
    await userEvent.click(
      dialog.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLElement,
    );
    await waitFor(() => expect(onOpenDefinition).toHaveBeenCalledWith('pipeline-new'));
    const request = calls.find(
      (call) => call.url.endsWith('/instantiate') && call.method === 'POST',
    );
    expect(JSON.parse(request?.body ?? '{}').resourceBindings).toEqual([
      {
        placeholder: '{{resource:build.buildConfigId}}',
        resourceType: 'BUILD_CONFIG',
        resourceId: 'config-9',
      },
    ]);
  });

  it('previews a shared template as a read-only portable view', async () => {
    sharedMode = true;
    renderTemplates();
    await screen.findByText('shared-release');
    await userEvent.click(screen.getByRole('button', { name: /详\s*情/ }));
    const dialog = await screen.findByRole('dialog');
    await userEvent.click(screen.getByText('JSON 明细'));
    const preview = dialog.querySelector(
      'textarea[aria-label="可移植模板预览"]',
    ) as HTMLTextAreaElement;
    expect(preview.readOnly).toBe(true);
    expect(preview.value).toContain('{{resource:build.buildConfigId}}');
    expect(preview.value).not.toContain('tenantId');
  });

  it('refuses to instantiate a shared template until every binding is filled', async () => {
    sharedMode = true;
    renderTemplates();
    await screen.findByText('shared-release');
    await userEvent.click(screen.getByRole('button', { name: '从模板创建流水线' }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(dialog.querySelector('input') as HTMLInputElement, {
      target: { value: 'shared-instance' },
    });
    await userEvent.click(
      dialog.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLElement,
    );
    expect(await screen.findByText('请先填写全部资源绑定。')).toBeTruthy();
    expect(calls.some((call) => call.url.endsWith('/instantiate') && call.method === 'POST')).toBe(
      false,
    );
  });

  it('rejects parameter defaults that are not a JSON object', async () => {
    sharedMode = true;
    renderTemplates();
    await screen.findByText('shared-release');
    await userEvent.click(screen.getByRole('button', { name: '从模板创建流水线' }));
    const binding = await screen.findByLabelText('{{resource:build.buildConfigId}}');
    await userEvent.click(binding);
    await userEvent.click(await screen.findByRole('option', { name: /widget-build/ }));
    const dialog = screen.getByRole('dialog');
    fireEvent.change(dialog.querySelector('input') as HTMLInputElement, {
      target: { value: 'shared-instance' },
    });
    fireEvent.change(
      dialog.querySelector('textarea[aria-label="实例参数默认值（JSON）"]') as HTMLTextAreaElement,
      { target: { value: '[]' } },
    );
    await userEvent.click(
      dialog.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLElement,
    );
    expect(await screen.findByText('实例参数默认值必须是 JSON 对象。')).toBeTruthy();
  });

  it('opens a local template for editing and saves an update', async () => {
    renderTemplates();
    await screen.findByText('release-template');
    await userEvent.click(screen.getByRole('button', { name: /详\s*情/ }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(dialog.querySelector('input') as HTMLInputElement, {
      target: { value: 'release-template-updated' },
    });
    await userEvent.click(
      dialog.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLElement,
    );
    await waitFor(() =>
      expect(
        calls.some(
          (call) => call.url === '/api/v1/pipeline-templates/template-1' && call.method === 'PUT',
        ),
      ).toBe(true),
    );
  });

  it('keeps a refused template save local and preserves the edited name', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string | URL, init?: RequestInit) => {
        const text = String(url);
        if (text === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
        if (text === '/api/v1/pipeline-templates/template-1' && init?.method === 'GET') {
          return json(TEMPLATE);
        }
        if (text === '/api/v1/pipeline-templates/template-1' && init?.method === 'PUT') {
          return json({ error: 'version moved', code: 'CONFLICT' }, 409);
        }
        if (text.startsWith('/api/v1/pipeline-templates?')) {
          return json({ records: [TEMPLATE], total: 1, size: 10, current: 1, pages: 1 });
        }
        if (text.startsWith('/api/v1/pipeline-template-shares?')) {
          return json({ records: [], total: 0, size: 10, current: 1, pages: 0 });
        }
        if (
          text.startsWith('/api/v1/build-configs?') ||
          text.startsWith('/api/v1/scripts?') ||
          text.startsWith('/api/v1/agents?') ||
          text.startsWith('/api/v1/alert-channels?') ||
          text.startsWith('/api/v1/assets?') ||
          text.startsWith('/api/v1/tenants/members?') ||
          text.startsWith('/api/v1/pipelines?')
        ) {
          return json({ records: [], total: 0, size: 200, current: 1, pages: 0 });
        }
        if (text === '/api/v1/platform/tenants') return json([]);
        return json(TEMPLATE);
      }),
    );
    renderTemplates();
    await screen.findByText('release-template');
    await userEvent.click(screen.getByRole('button', { name: /详\s*情/ }));
    const dialog = await screen.findByRole('dialog');
    const name = dialog.querySelector('input') as HTMLInputElement;
    fireEvent.change(name, { target: { value: 'release-template-unsaved' } });
    await userEvent.click(
      dialog.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLElement,
    );

    expect(
      await within(dialog).findByText('这个对象在你读取之后被人改过，刷新后再试'),
    ).toBeTruthy();
    expect(screen.getByDisplayValue('release-template-unsaved')).toBeTruthy();
    expect(screen.getByRole('dialog')).toBeTruthy();
  });

  it('asks before discarding a dirty template draft', async () => {
    renderTemplates();
    await screen.findByText('release-template');
    await userEvent.click(screen.getByRole('button', { name: /新建模板/ }));
    const dialog = await screen.findByRole('dialog');
    fireEvent.change(dialog.querySelector('input') as HTMLInputElement, {
      target: { value: 'unsaved-template' },
    });
    await userEvent.click(
      dialog.querySelector('.ant-modal-footer .ant-btn:not(.ant-btn-primary)') as HTMLElement,
    );

    expect((await screen.findAllByText('这份编辑还没有保存')).length).toBeGreaterThan(0);
    fireEvent.click(await screen.findByRole('button', { name: '再想想' }));
    expect(screen.getByDisplayValue('unsaved-template')).toBeTruthy();
  });

  it('deletes a local template after confirmation', async () => {
    renderTemplates();
    await screen.findByText('release-template');
    await userEvent.click(screen.getByRole('button', { name: '删除' }));
    const confirm = await screen.findByRole('tooltip');
    await userEvent.click(
      confirm.querySelector('.ant-popconfirm-buttons .ant-btn-primary') as HTMLElement,
    );
    await waitFor(() =>
      expect(
        calls.some(
          (call) =>
            call.url === '/api/v1/pipeline-templates/template-1' && call.method === 'DELETE',
        ),
      ).toBe(true),
    );
  });

  it('exercises library search, refresh, share and modal cancel controls', async () => {
    renderTemplates();
    await screen.findByText('release-template');
    const search = screen.getByPlaceholderText('名称');
    fireEvent.change(search, { target: { value: 'release' } });
    fireEvent.keyDown(search, { key: 'Enter', code: 'Enter' });
    const reload = screen.getAllByRole('button', { name: 'reload' })[0];
    if (!reload) throw new Error('template reload button is missing');
    await userEvent.click(reload);
    await userEvent.click(screen.getByRole('button', { name: '共享' }));
    const lastDialog = async () => {
      const dialog = (await screen.findAllByRole('dialog')).at(-1);
      if (!dialog) throw new Error('template dialog is missing');
      return dialog;
    };
    let dialog = await lastDialog();
    await userEvent.click(
      dialog.querySelector('.ant-modal-footer .ant-btn:not(.ant-btn-primary)') as HTMLElement,
    );
    await userEvent.click(screen.getByRole('button', { name: '从模板创建流水线' }));
    dialog = await lastDialog();
    await userEvent.click(
      dialog.querySelector('.ant-modal-footer .ant-btn:not(.ant-btn-primary)') as HTMLElement,
    );
    await userEvent.click(screen.getByRole('button', { name: /新建模板/ }));
    dialog = await lastDialog();
    await userEvent.click(
      dialog.querySelector('.ant-modal-footer .ant-btn:not(.ant-btn-primary)') as HTMLElement,
    );
  });

  it('shows the empty library state', async () => {
    emptyMode = true;
    renderTemplates();
    expect(await screen.findByText('还没有模板。可从现有流水线保存，或直接新建。')).toBeTruthy();
  });

  it('creates a template from the structured stage editor', async () => {
    renderTemplates();
    await screen.findByText('release-template');
    await userEvent.click(screen.getByRole('button', { name: /新建模板/ }));
    const dialog = await screen.findByRole('dialog');
    const name = dialog.querySelector('input') as HTMLInputElement;
    fireEvent.change(name, { target: { value: 'compliance-template' } });
    // The editor starts with one empty stage; saving submits exactly that structure.
    await userEvent.click(
      dialog.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLElement,
    );
    await waitFor(() =>
      expect(
        calls.some((call) => call.url === '/api/v1/pipeline-templates' && call.method === 'POST'),
      ).toBe(true),
    );
    const post = calls.find(
      (call) => call.url === '/api/v1/pipeline-templates' && call.method === 'POST',
    );
    expect(post?.body).toContain('"stageKey":"stage-');
    expect(post?.body).not.toContain('"configJson"');
  });

  it('keeps a failed template list in the panel and re-reads on retry', async () => {
    let fail = true;
    let listReads = 0;
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string | URL) => {
        const text = String(url);
        if (text === '/api/v1/csrf') return json({ token: 'csrf', headerName: 'X-CSRF' });
        if (text.startsWith('/api/v1/pipeline-template-shares?'))
          return json({ records: [], total: 0, size: 10, current: 1, pages: 0 });
        if (text.startsWith('/api/v1/pipeline-templates?')) {
          listReads += 1;
          if (fail) {
            return json({ error: 'control plane down', code: 'INTERNAL_ERROR' }, 500);
          }
          return json({ records: [TEMPLATE], total: 1, size: 10, current: 1, pages: 1 });
        }
        if (
          text.startsWith('/api/v1/scripts?') ||
          text.startsWith('/api/v1/agents?') ||
          text.startsWith('/api/v1/alert-channels?') ||
          text.startsWith('/api/v1/assets?') ||
          text.startsWith('/api/v1/tenants/members?') ||
          text.startsWith('/api/v1/build-configs?') ||
          text.startsWith('/api/v1/pipelines?') ||
          text === '/api/v1/platform/tenants'
        ) {
          return text === '/api/v1/platform/tenants'
            ? json([])
            : json({ records: [], total: 0, size: 200, current: 1, pages: 0 });
        }
        return json(TEMPLATE);
      }),
    );

    renderTemplates();

    expect(await screen.findByText('control plane down')).toBeTruthy();
    fail = false;
    const before = listReads;
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByText('release-template')).toBeTruthy();
    expect(listReads).toBeGreaterThan(before);
  });
});
