// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { AiModelView, AiProviderView, Failure } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { AiModels } from './AiModels';

function answered(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status });
}

const PROVIDER: AiProviderView = {
  id: 'p-1',
  providerCode: 'acme',
  name: 'Acme Cloud',
  logoKey: null,
  baseUrl: 'https://api.example.com/v1',
  capabilities: ['CHAT', 'EMBEDDING'],
  sortOrder: 0,
  enabled: true,
  hasCredential: true,
  selectedModelCount: 1,
  createdAtEpochMillis: 1,
  updatedAtEpochMillis: 2,
};

const MODEL: AiModelView = {
  id: 'm-1',
  providerId: 'p-1',
  providerCode: 'acme',
  providerName: 'Acme Cloud',
  providerEnabled: true,
  modelType: 'CHAT',
  modelName: 'chat-large',
  displayName: 'Chat Large',
  defaultParams: {},
  extData: {},
  sortOrder: 0,
  enabled: true,
  tenantEnabled: true,
  isDefault: true,
  paramsOverride: {},
  hasCredential: true,
  usable: true,
};

const OPENAI_PROVIDER: AiProviderView = {
  ...PROVIDER,
  id: 'p-openai',
  providerCode: 'openai',
  name: 'OpenAI',
  baseUrl: 'https://api.openai.com/v1',
  selectedModelCount: 0,
};

let calls: Array<{ method: string; url: string; body?: unknown }>;
let providerWrites: boolean;

beforeEach(() => {
  calls = [];
  providerWrites = false;
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      const method = init?.method ?? 'GET';
      calls.push({ method, url, body: init?.body });
      if (url === '/api/v1/csrf') {
        return answered(200, { token: 'csrf-1', headerName: 'X-CSRF' });
      }
      if (url === '/api/v1/ai/providers' && method === 'GET') {
        return answered(200, [PROVIDER]);
      }
      if (url === '/api/v1/ai/models') {
        return answered(200, [MODEL]);
      }
      if (url.includes('/credential') && method === 'PUT') {
        return new Response(null, { status: 204 });
      }
      if (url.includes('/preference') && method === 'PUT') {
        return answered(200, MODEL);
      }
      if (url === '/api/v1/ai/providers' && method === 'POST') {
        providerWrites = true;
        return answered(200, { ...PROVIDER, id: 'p-2' });
      }
      return answered(200, {});
    }),
  );
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const reportSlots = new Map<string, (failure: Failure | null) => void>();
const report: Reporter = (owner) => {
  let slot = reportSlots.get(owner);
  if (slot === undefined) {
    slot = () => {};
    reportSlots.set(owner, slot);
  }
  return slot;
};

function renderModels(platformAdmin: boolean, owner: boolean) {
  return render(
    <FailureReporterProvider report={report}>
      <AiModels
        platformAdmin={platformAdmin}
        canManageTenantModels={owner}
        onChanged={async () => {}}
      />
    </FailureReporterProvider>,
  );
}

describe('AI model settings permissions', () => {
  it('keeps a regular member read-only and never renders a key value', async () => {
    renderModels(false, false);
    expect(await screen.findByText('Chat Large')).toBeTruthy();
    expect(screen.getByText('https://api.example.com/v1')).toBeTruthy();
    expect(screen.queryByRole('button', { name: '新增厂商' })).toBeNull();
    expect(screen.queryByRole('button', { name: '新增模型' })).toBeNull();
    expect(screen.queryByRole('textbox', { name: 'API Key' })).toBeNull();
    expect(screen.queryByRole('button', { name: '保存密钥' })).toBeNull();
    expect(screen.getByText(/只能查看密钥状态与模型目录/)).toBeTruthy();
    expect(document.body.textContent).not.toContain('super-secret-key');
  });

  it('shows tenant controls to OWNER without platform catalogue write buttons', async () => {
    const user = userEvent.setup();
    renderModels(false, true);
    expect(await screen.findByText('Chat Large')).toBeTruthy();
    expect(screen.queryByRole('button', { name: '新增厂商' })).toBeNull();
    expect(screen.queryByRole('button', { name: '新增模型' })).toBeNull();

    const key = screen.getByLabelText('API Key');
    await user.type(key, 'super-secret-key');
    await user.click(screen.getByRole('button', { name: /保存密钥/ }));

    await waitFor(() =>
      expect(
        calls.some(
          (call) =>
            call.method === 'PUT' &&
            call.url === '/api/v1/ai/providers/p-1/credential' &&
            call.body === JSON.stringify({ apiKey: 'super-secret-key' }),
        ),
      ).toBe(true),
    );
    expect(document.body.textContent).not.toContain('super-secret-key');
  });

  it('lets a pure platform administrator maintain the global catalogue', async () => {
    renderModels(true, false);
    expect(await screen.findByText('Chat Large')).toBeTruthy();
    expect(screen.getByRole('button', { name: /新增厂商/ })).toBeTruthy();
    expect(screen.getByRole('button', { name: /新增模型/ })).toBeTruthy();
    expect(screen.queryByRole('textbox', { name: 'API Key' })).toBeNull();
    expect(screen.queryByRole('button', { name: '设为默认' })).toBeNull();
    expect(providerWrites).toBe(false);
  });

  it('tests an unsaved key explicitly without a credential PUT', async () => {
    const user = userEvent.setup();
    vi.mocked(fetch).mockImplementation(async (input, init) => {
      const url = String(input);
      const method = init?.method ?? 'GET';
      calls.push({ method, url, body: init?.body });
      if (url === '/api/v1/csrf') return answered(200, { token: 't', headerName: 'X-CSRF' });
      if (url === '/api/v1/ai/providers' && method === 'GET') return answered(200, [PROVIDER]);
      if (url === '/api/v1/ai/models') return answered(200, [MODEL]);
      if (url.endsWith('/check')) {
        return answered(200, { ok: true, category: 'OK', detail: 'ok', model: 'chat-large' });
      }
      return answered(200, {});
    });
    renderModels(false, true);
    await screen.findByText('Chat Large');
    await user.type(screen.getByLabelText('API Key'), 'temporary-key');
    await user.click(screen.getByRole('button', { name: '测试连接' }));

    await screen.findByText(/连接成功/);
    const check = calls.find((call) => call.url.endsWith('/check'));
    expect(check?.body).toBe(JSON.stringify({ apiKey: 'temporary-key' }));
    expect(calls.some((call) => call.url.includes('/credential') && call.method === 'PUT')).toBe(
      false,
    );
  });

  it('offers the preset catalogue when a preset provider is selected', async () => {
    vi.mocked(fetch).mockImplementation(async (input, init) => {
      const url = String(input);
      const method = init?.method ?? 'GET';
      if (url === '/api/v1/csrf') return answered(200, { token: 't', headerName: 'X-CSRF' });
      if (url === '/api/v1/ai/providers' && method === 'GET')
        return answered(200, [OPENAI_PROVIDER]);
      if (url === '/api/v1/ai/models') return answered(200, []);
      return answered(200, {});
    });
    renderModels(true, false);
    expect(await screen.findByText('https://api.openai.com/v1')).toBeTruthy();
    // Presets already filed are not offered again; the rest of the catalogue carries an Add action
    // and a type filter. (Opening the add dialog is covered by manual/e2e runs - the jsdom Modal
    // motion does not settle reliably under fake timers.)
    expect(screen.getByText('gpt-6-astra')).toBeTruthy();
    expect(screen.getAllByRole('button', { name: /添\s*加/ }).length).toBeGreaterThan(0);
    expect(screen.getAllByText(/对\s*话/).length).toBeGreaterThan(0);
  });

  it('echoes the row into the edit dialog (form values are initial values)', async () => {
    const user = userEvent.setup();
    renderModels(true, true);
    expect(await screen.findByText('Chat Large')).toBeTruthy();
    const editButton = screen.getAllByRole('button', { name: /编\s*辑/ })[0];
    expect(editButton).toBeTruthy();
    if (editButton !== undefined) {
      fireEvent.click(editButton);
    }
    expect(await screen.findByText(/编\s*辑\s*AI\s*厂\s*商/)).toBeTruthy();
    // The dialog opens pre-filled from the row, not from a late store write.
    expect((document.getElementById('name') as HTMLInputElement).value).toBe('Acme Cloud');
    expect((document.getElementById('baseUrl') as HTMLInputElement).value).toBe(
      'https://api.example.com/v1',
    );
    await user.keyboard('{Escape}');
  }, 8000);
});
