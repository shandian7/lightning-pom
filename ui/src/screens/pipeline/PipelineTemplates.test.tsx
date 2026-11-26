import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { PermissionView } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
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
const calls: { url: string; method: string; body?: string }[] = [];
const report: Reporter = () => vi.fn();

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

beforeEach(() => {
  calls.length = 0;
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
      if (text.startsWith('/api/v1/pipeline-templates?'))
        return json({ records: [TEMPLATE], total: 1, size: 10, current: 1, pages: 1 });
      if (text === '/api/v1/pipeline-templates/template-1') return json(TEMPLATE);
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
    <PermissionProvider tenant="t-1" loader={async () => permissions}>
      <PipelineTemplates report={report} onBack={vi.fn()} onOpenDefinition={onOpenDefinition} />
    </PermissionProvider>,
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

  it('creates a template from stage JSON', async () => {
    renderTemplates();
    await screen.findByText('release-template');
    await userEvent.click(screen.getByRole('button', { name: /新建模板/ }));
    const dialog = await screen.findByRole('dialog');
    const name = dialog.querySelector('input') as HTMLInputElement;
    fireEvent.change(name, { target: { value: 'compliance-template' } });
    const stages = dialog.querySelector('textarea[aria-label="阶段"]') as HTMLTextAreaElement;
    fireEvent.change(stages, { target: { value: JSON.stringify(TEMPLATE.stages) } });
    await userEvent.click(
      dialog.querySelector('.ant-modal-footer .ant-btn-primary') as HTMLElement,
    );
    await waitFor(() =>
      expect(
        calls.some((call) => call.url === '/api/v1/pipeline-templates' && call.method === 'POST'),
      ).toBe(true),
    );
  });
});
