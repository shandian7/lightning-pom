// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { PlusOutlined } from '@ant-design/icons';
import { Button, Select, Space, Switch, Tooltip, Typography } from 'antd';
import { t } from '../../i18n/i18n';
import type { AiChatModel } from './useAiChat';

export function AiChatToolbar(props: { chat: AiChatModel }) {
  const chat = props.chat;
  return (
    <div className="lp-ai-toolbar">
      <div className="lp-ai-toolbar-group">
        {chat.canUseMcp && chat.mcpServers.length > 0 ? (
          <Select
            allowClear
            className="lp-ai-mcp-select"
            aria-label={t('ai.mcp.server')}
            value={chat.selectedMcp}
            onChange={chat.selectMcp}
            disabled={chat.streaming}
            placeholder={t('ai.mcp.none')}
            options={chat.mcpServers.map((server) => ({
              value: server.id,
              label: `${server.name} (${server.approvedToolCount})`,
            }))}
          />
        ) : null}
        {chat.selectedMcp ? (
          <Typography.Text type="secondary" className="lp-ai-mcp-boundary">
            {t('ai.mcp.dataBoundary')}
          </Typography.Text>
        ) : null}
        {chat.canUseKb && chat.datasets.length > 0 ? (
          <Select
            mode="multiple"
            allowClear
            className="lp-ai-kb-select"
            aria-label={t('ai.chat.datasets')}
            value={chat.selectedDatasets}
            onChange={chat.selectDatasets}
            disabled={chat.streaming}
            placeholder={t('ai.chat.datasets')}
            options={chat.datasets.map((dataset) => ({ value: dataset.id, label: dataset.name }))}
          />
        ) : null}
        <Select
          className="lp-ai-model-select"
          aria-label={t('ai.chat.model')}
          value={chat.selectedModel}
          loading={chat.modelsLoading}
          onChange={chat.setSelectedModel}
          placeholder={t('ai.chat.model')}
          options={chat.modelOptions}
        />
      </div>
      <div className="lp-ai-toolbar-group">
        {chat.canUseKb ? (
          <Tooltip title={t('ai.chat.kbSearchHint')}>
            <Space size={6}>
              <Switch
                aria-label={t('ai.chat.kbSearch')}
                checked={chat.kbSearch}
                onChange={chat.setKbSearch}
                disabled={chat.streaming}
              />
              <Typography.Text>{t('ai.chat.kbSearch')}</Typography.Text>
            </Space>
          </Tooltip>
        ) : null}
        <Tooltip title={t('ai.chat.structuredHint')}>
          <Space size={6}>
            <Switch
              aria-label={t('ai.chat.structured')}
              checked={chat.structured}
              onChange={chat.setStructured}
              disabled={chat.streaming || Boolean(chat.selectedMcp) || chat.kbSearch}
            />
            <Typography.Text>{t('ai.chat.structured')}</Typography.Text>
          </Space>
        </Tooltip>
        <Button
          icon={<PlusOutlined />}
          onClick={chat.newChat}
          disabled={chat.messages.length === 0}
        >
          {t('ai.chat.new')}
        </Button>
      </div>
    </div>
  );
}
