import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { AiConfigView } from '../../api/api';
import { PermissionProvider } from '../../permissions/PermissionProvider';
import { AiChat } from './AiChat';

const listModels = vi.fn();
const streamChat = vi.fn();
const report = () => () => {};

vi.mock('../../api/api', async () => {
  const actual = await vi.importActual<typeof import('../../api/api')>('../../api/api');
  return {
    ...actual,
    listAiModels: (...args: unknown[]) => listModels(...args),
    streamAiChat: (...args: unknown[]) => streamChat(...args),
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
