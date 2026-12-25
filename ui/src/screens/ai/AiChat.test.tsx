// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { ReactElement } from 'react';
import type {
  AiConfigView,
  AiModelView,
  KbDatasetView,
  KbSourceEvent,
  McpToolTraceEvent,
  PermissionView,
} from '../../api/api';
import { FailureReporterProvider } from '../../components/FailureReporter';
import { PermissionProvider } from '../../permissions/PermissionProvider';
import { AiChat } from './AiChat';

const listModels = vi.fn();
const streamChat = vi.fn();
const listSelectable = vi.fn();
const listDatasets = vi.fn();
const report = () => () => {};
const withReport = (node: ReactElement) => (
  <FailureReporterProvider report={report}>{node}</FailureReporterProvider>
);

vi.mock('../../api/api', async () => {
  const actual = await vi.importActual<typeof import('../../api/api')>('../../api/api');
  return {
    ...actual,
    listAiModels: (...args: unknown[]) => listModels(...args),
    streamAiChat: (...args: unknown[]) => streamChat(...args),
    listSelectableMcpServers: (...args: unknown[]) => listSelectable(...args),
    listKbDatasets: (...args: unknown[]) => listDatasets(...args),
  };
});

afterEach(() => {
  cleanup();
  vi.clearAllMocks();
  window.location.hash = '#/ai';
});

const config: AiConfigView = {
  source: 'NONE',
  modelId: null,
  providerId: null,
  providerName: null,
  model: null,
  displayName: null,
  baseUrl: null,
  apiKeyMasked: '****',
  tenantOverride: false,
  legacyVariablesPresent: false,
  chatAvailable: false,
  embeddingAvailable: false,
};

const providerConfig: AiConfigView = { ...config, source: 'PROVIDER', chatAvailable: true };

const chatModel: AiModelView = {
  id: 'm1',
  providerId: 'p1',
  providerCode: 'openai',
  providerName: 'OpenAI',
  providerEnabled: true,
  modelType: 'CHAT',
  modelName: 'gpt-test',
  displayName: 'GPT Test',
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

function permissionLoader(canManage: boolean) {
  return async () => ({
    userId: 'u1',
    tenantId: 't1',
    platformAdmin: false,
    roles: [],
    actions: ['USE_AI_CHAT', ...(canManage ? ['MANAGE_TENANT_AI_MODELS'] : [])],
    menus: ['ai'],
    buttons: [],
    scopes: {},
  });
}

function mcpPermissionLoader(canUseMcp: boolean) {
  return async () => ({
    userId: 'u1',
    tenantId: 't1',
    platformAdmin: false,
    roles: [],
    actions: ['USE_AI_CHAT', ...(canUseMcp ? ['USE_EXTERNAL_MCP'] : [])],
    menus: ['ai'],
    buttons: [],
    scopes: {},
  });
}

function kbPermissionLoader() {
  return async () => ({
    userId: 'u1',
    tenantId: 't1',
    platformAdmin: false,
    roles: [],
    actions: ['USE_AI_CHAT', 'USE_KB_SEARCH'],
    menus: ['ai'],
    buttons: [],
    scopes: {},
  });
}

const kbDatasets: KbDatasetView[] = [
  {
    id: 'ds-1',
    name: '运维手册',
    description: null,
    topK: 8,
    scoreThreshold: 0.2,
    status: 'ACTIVE',
    createdBy: 'owner',
    createdAt: '2026-12-08T00:00:00Z',
    updatedAt: '2026-12-08T00:00:00Z',
  },
  {
    id: 'ds-2',
    name: '故障案例',
    description: null,
    topK: 6,
    scoreThreshold: 0.3,
    status: 'ACTIVE',
    createdBy: 'owner',
    createdAt: '2026-12-08T00:00:00Z',
    updatedAt: '2026-12-08T00:00:00Z',
  },
];

function renderChat(loader: () => Promise<PermissionView>, chatConfig: AiConfigView = config) {
  return render(
    <PermissionProvider tenant="t1" loader={loader}>
      {withReport(
        <AiChat config={chatConfig} canConfigureModels={false} onOpenModels={() => {}} />,
      )}
    </PermissionProvider>,
  );
}

async function bindServer(name: string) {
  const select = await screen.findByRole('combobox', { name: 'MCP 服务' });
  fireEvent.mouseDown(select.closest('.ant-select-selector') ?? select);
  fireEvent.click(await screen.findByText(name));
}

async function bindDataset(name: string) {
  const select = await screen.findByRole('combobox', { name: '知识库数据集' });
  fireEvent.mouseDown(select.closest('.ant-select-selector') ?? select);
  fireEvent.click(await screen.findByText(name));
}

describe('AI chat empty state', () => {
  it('shows the model-settings action to an OWNER', async () => {
    listModels.mockResolvedValue([]);
    render(
      <PermissionProvider tenant="t1" loader={permissionLoader(true)}>
        {withReport(<AiChat config={config} canConfigureModels onOpenModels={() => {}} />)}
      </PermissionProvider>,
    );
    expect(await screen.findByText('前往模型配置')).toBeTruthy();
  });

  it('does not offer settings to an ordinary member', async () => {
    listModels.mockResolvedValue([]);
    render(
      <PermissionProvider tenant="t1" loader={permissionLoader(false)}>
        {withReport(<AiChat config={config} canConfigureModels={false} onOpenModels={() => {}} />)}
      </PermissionProvider>,
    );
    expect(
      await screen.findByText('请联系本租户 OWNER 启用模型并配置密钥，或联系平台管理员维护目录。'),
    ).toBeTruthy();
    expect(screen.queryByText('前往模型配置')).toBeNull();
  });
});

describe('AI chat MCP binding', () => {
  it('never asks for selectable servers without USE_EXTERNAL_MCP', async () => {
    listModels.mockResolvedValue([chatModel]);
    listSelectable.mockResolvedValue([]);
    renderChat(mcpPermissionLoader(false), providerConfig);
    expect(await screen.findByRole('combobox', { name: '对话模型' })).toBeTruthy();
    expect(listSelectable).not.toHaveBeenCalled();
    expect(screen.queryByRole('combobox', { name: 'MCP 服务' })).toBeNull();
  });

  it('offers the selectable servers and locks structured output once one is bound', async () => {
    listModels.mockResolvedValue([chatModel]);
    listSelectable.mockResolvedValue([
      { id: 's1', name: 'Ops', description: null, approvedToolCount: 2 },
    ]);
    renderChat(mcpPermissionLoader(true), providerConfig);

    await bindServer('Ops (2)');
    expect(
      await screen.findByText('工具定义、消息和结果会发送给模型提供方及所选 MCP 服务。'),
    ).toBeTruthy();
    const structured = screen.getByRole('switch', { name: '结构化 JSON' }) as HTMLButtonElement;
    expect(structured.disabled).toBe(true);
  });

  it('sends the bound server id and renders the tool trace', async () => {
    listModels.mockResolvedValue([chatModel]);
    listSelectable.mockResolvedValue([
      { id: 's1', name: 'Ops', description: null, approvedToolCount: 2 },
    ]);
    const started: McpToolTraceEvent = {
      callId: 'c1',
      serverId: 's1',
      serverName: 'Ops',
      toolName: 'list_incidents',
      status: 'RUNNING',
    };
    const finished: McpToolTraceEvent = {
      ...started,
      status: 'OK',
      argumentsMasked: '{"region":"cn"}',
      outputExcerptMasked: '[]',
      durationMillis: 12,
    };
    streamChat.mockImplementation(
      async (
        _body: unknown,
        options: {
          onDelta?: (d: string) => void;
          onDone?: (d: string) => void;
          onToolEvent?: (e: 'tool_start' | 'tool_result', t: McpToolTraceEvent) => void;
        },
      ) => {
        options.onToolEvent?.('tool_start', started);
        options.onDelta?.('正在查询');
        options.onToolEvent?.('tool_result', finished);
        options.onDone?.('OK');
        return null;
      },
    );
    renderChat(mcpPermissionLoader(true), providerConfig);

    expect(await screen.findByRole('combobox', { name: '对话模型' })).toBeTruthy();
    await bindServer('Ops (2)');
    fireEvent.change(screen.getByLabelText('消息输入'), { target: { value: '查一下故障' } });
    fireEvent.click(screen.getByRole('button', { name: /发送/ }));

    expect(await screen.findByText('list_incidents')).toBeTruthy();
    expect(streamChat).toHaveBeenCalledTimes(1);
    const body = streamChat.mock.calls[0]?.[0] as { mcpServerIds?: string[] | null };
    expect(body.mcpServerIds).toEqual(['s1']);
  });

  it('aborts the in-flight request when the run is stopped', async () => {
    listModels.mockResolvedValue([chatModel]);
    listSelectable.mockResolvedValue([]);
    let capturedSignal: AbortSignal | undefined;
    streamChat.mockImplementation(
      async (_body: unknown, options: { signal?: AbortSignal }) =>
        new Promise<null>((resolve) => {
          capturedSignal = options.signal;
          options.signal?.addEventListener('abort', () => resolve(null));
        }),
    );
    renderChat(mcpPermissionLoader(true), providerConfig);

    expect(await screen.findByRole('combobox', { name: '对话模型' })).toBeTruthy();
    fireEvent.change(screen.getByLabelText('消息输入'), { target: { value: '查一下故障' } });
    fireEvent.click(screen.getByRole('button', { name: /发送/ }));
    fireEvent.click(await screen.findByRole('button', { name: /停止/ }));

    expect(capturedSignal?.aborted).toBe(true);
  });
});

describe('AI chat knowledge-base binding', () => {
  it('loads the ACTIVE datasets once for a user who may search them', async () => {
    listModels.mockResolvedValue([chatModel]);
    listDatasets.mockResolvedValue(kbDatasets);
    renderChat(kbPermissionLoader(), providerConfig);

    const select = await screen.findByRole('combobox', { name: '知识库数据集' });
    expect(listDatasets).toHaveBeenCalledWith('ACTIVE');
    fireEvent.mouseDown(select.closest('.ant-select-selector') ?? select);
    expect(await screen.findByText('运维手册')).toBeTruthy();
    expect(screen.getByText('故障案例')).toBeTruthy();
  });

  it('selects several datasets, turns kbSearch on and sends both in the body', async () => {
    listModels.mockResolvedValue([chatModel]);
    listDatasets.mockResolvedValue(kbDatasets);
    streamChat.mockImplementation(
      async (_body: unknown, options: { onDone?: (data: string) => void }) => {
        options.onDone?.('OK');
        return null;
      },
    );
    renderChat(kbPermissionLoader(), providerConfig);

    await bindDataset('运维手册');
    await bindDataset('故障案例');
    const kbSwitch = await screen.findByRole('switch', { name: '使用 kb_search 工具' });
    expect(kbSwitch.getAttribute('aria-checked')).toBe('true');

    fireEvent.change(screen.getByLabelText('消息输入'), { target: { value: '怎么轮转密钥' } });
    fireEvent.click(screen.getByRole('button', { name: /发送/ }));

    expect(streamChat).toHaveBeenCalledTimes(1);
    const body = streamChat.mock.calls[0]?.[0] as {
      datasetIds?: string[] | null;
      kbSearch?: boolean | null;
    };
    expect(body.datasetIds).toEqual(['ds-1', 'ds-2']);
    expect(body.kbSearch).toBe(true);
  });

  it('keeps structured usable with only datasets chosen once kbSearch is off', async () => {
    listModels.mockResolvedValue([chatModel]);
    listDatasets.mockResolvedValue(kbDatasets);
    renderChat(kbPermissionLoader(), providerConfig);

    await bindDataset('运维手册');
    let structured = screen.getByRole('switch', { name: '结构化 JSON' }) as HTMLButtonElement;
    expect(structured.disabled).toBe(true);

    fireEvent.click(screen.getByRole('switch', { name: '使用 kb_search 工具' }));
    structured = screen.getByRole('switch', { name: '结构化 JSON' }) as HTMLButtonElement;
    expect(structured.disabled).toBe(false);
    fireEvent.click(structured);
    structured = screen.getByRole('switch', { name: '结构化 JSON' }) as HTMLButtonElement;
    expect(structured.getAttribute('aria-checked')).toBe('true');
  });

  it('locks structured output while an MCP server is bound', async () => {
    listModels.mockResolvedValue([chatModel]);
    listSelectable.mockResolvedValue([
      { id: 's1', name: 'Ops', description: null, approvedToolCount: 2 },
    ]);
    renderChat(mcpPermissionLoader(true), providerConfig);

    await bindServer('Ops (2)');
    const structured = screen.getByRole('switch', { name: '结构化 JSON' }) as HTMLButtonElement;
    expect(structured.disabled).toBe(true);
  });

  it('renders the knowledge sources under the assistant answer', async () => {
    listModels.mockResolvedValue([chatModel]);
    listDatasets.mockResolvedValue(kbDatasets);
    const sources: KbSourceEvent[] = [
      {
        documentId: 'd1',
        datasetId: 'ds-1',
        documentTitle: '运维手册',
        heading: '密钥轮转',
        score: 0.91,
        ordinal: 2,
      },
      {
        documentId: 'd1',
        datasetId: 'ds-1',
        documentTitle: '运维手册',
        heading: '密钥轮转',
        score: 0.87,
        ordinal: 3,
      },
    ];
    streamChat.mockImplementation(
      async (
        _body: unknown,
        options: {
          onDelta?: (delta: string) => void;
          onKbSources?: (incoming: KbSourceEvent[]) => void;
          onDone?: (data: string) => void;
        },
      ) => {
        options.onKbSources?.(sources);
        options.onDelta?.('答案');
        options.onDone?.('OK');
        return null;
      },
    );
    renderChat(kbPermissionLoader(), providerConfig);

    await bindDataset('运维手册');
    fireEvent.change(screen.getByLabelText('消息输入'), { target: { value: '怎么轮转密钥' } });
    fireEvent.click(screen.getByRole('button', { name: /发送/ }));

    expect(await screen.findByText('知识来源')).toBeTruthy();
    expect(await screen.findByText('运维手册 · 密钥轮转 · 0.91')).toBeTruthy();
    expect(screen.getByText('运维手册 · 密钥轮转 · 0.87')).toBeTruthy();
  });
});
