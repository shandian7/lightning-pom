import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { AiConfigView, AiModelView, McpToolTraceEvent, PermissionView } from '../../api/api';
import { PermissionProvider } from '../../permissions/PermissionProvider';
import { AiChat } from './AiChat';

const listModels = vi.fn();
const streamChat = vi.fn();
const listSelectable = vi.fn();
const report = () => () => {};

vi.mock('../../api/api', async () => {
  const actual = await vi.importActual<typeof import('../../api/api')>('../../api/api');
  return {
    ...actual,
    listAiModels: (...args: unknown[]) => listModels(...args),
    streamAiChat: (...args: unknown[]) => streamChat(...args),
    listSelectableMcpServers: (...args: unknown[]) => listSelectable(...args),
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

function renderChat(loader: () => Promise<PermissionView>, chatConfig: AiConfigView = config) {
  return render(
    <PermissionProvider tenant="t1" loader={loader}>
      <AiChat
        report={report}
        config={chatConfig}
        canConfigureModels={false}
        onOpenModels={() => {}}
      />
    </PermissionProvider>,
  );
}

async function bindServer(name: string) {
  const select = await screen.findByRole('combobox', { name: 'MCP 服务' });
  fireEvent.mouseDown(select.closest('.ant-select-selector') ?? select);
  fireEvent.click(await screen.findByText(name));
}

describe('AI chat empty state', () => {
  it('shows the model-settings action to an OWNER', async () => {
    listModels.mockResolvedValue([]);
    render(
      <PermissionProvider tenant="t1" loader={permissionLoader(true)}>
        <AiChat report={report} config={config} canConfigureModels onOpenModels={() => {}} />
      </PermissionProvider>,
    );
    expect(await screen.findByText('前往模型配置')).toBeTruthy();
  });

  it('does not offer settings to an ordinary member', async () => {
    listModels.mockResolvedValue([]);
    render(
      <PermissionProvider tenant="t1" loader={permissionLoader(false)}>
        <AiChat
          report={report}
          config={config}
          canConfigureModels={false}
          onOpenModels={() => {}}
        />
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
