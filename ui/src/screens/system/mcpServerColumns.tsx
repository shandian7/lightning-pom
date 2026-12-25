// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { DeleteOutlined, EditOutlined, ToolOutlined } from '@ant-design/icons';
import { Button, Flex, Popconfirm, Progress, Space, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import type { McpServerView } from '../../api/api';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';
import { TEST_CATEGORY_KEYS, hostOf, type TestNotice } from './mcpServerForm';

export function mcpServerColumns(params: {
  busyId: string | null;
  tested: Record<string, TestNotice>;
  synced: Record<string, string>;
  onEdit: (server: McpServerView) => void;
  onTest: (server: McpServerView) => void;
  onOpenTools: (server: McpServerView) => void;
  onSync: (server: McpServerView) => void;
  onToggleEnabled: (server: McpServerView) => void;
  onRemove: (server: McpServerView) => void;
}): TableProps<McpServerView>['columns'] {
  const { busyId, tested, synced, onEdit, onTest, onOpenTools, onSync, onToggleEnabled, onRemove } =
    params;
  return [
    {
      title: t('mcp.servers.column.name'),
      dataIndex: 'name',
      key: 'name',
      width: 190,
      render: (name: string, row) => (
        <Space orientation="vertical" size={2} align="start">
          <Typography.Text strong className="lp-mcp-name">
            {name}
          </Typography.Text>
          {row.description ? (
            <Typography.Text type="secondary" className="lp-mcp-description">
              {row.description}
            </Typography.Text>
          ) : null}
        </Space>
      ),
    },
    {
      title: t('mcp.servers.column.url'),
      dataIndex: 'url',
      key: 'url',
      width: 260,
      render: (url: string) => (
        <span className="lp-mcp-url">
          <Typography.Text strong>{hostOf(url)}</Typography.Text>
          <Typography.Text type="secondary" className="lp-mcp-url-full">
            {url}
          </Typography.Text>
        </span>
      ),
    },
    {
      title: t('mcp.servers.column.state'),
      dataIndex: 'enabled',
      key: 'enabled',
      width: 110,
      render: (enabled: boolean) => (
        <Tag color={enabled ? 'green' : 'default'}>
          {enabled ? t('mcp.servers.enabled') : t('mcp.servers.disabled')}
        </Tag>
      ),
    },
    {
      title: t('mcp.servers.column.review'),
      key: 'review',
      width: 190,
      render: (_, row) => {
        const total = row.totalToolCount;
        const approved = row.approvedToolCount;
        const percent = total === 0 ? 0 : Math.min(100, Math.round((approved / total) * 100));
        return (
          <span className="lp-mcp-progress">
            {total === 0 ? (
              <Typography.Text type="secondary">{t('mcp.servers.progressEmpty')}</Typography.Text>
            ) : (
              <>
                <Progress
                  percent={percent}
                  size="small"
                  aria-label={t('mcp.servers.reviewProgress')}
                />
                <Typography.Text type="secondary">
                  {t('mcp.servers.progressText', { approved, total })}
                </Typography.Text>
              </>
            )}
            {row.pendingToolCount > 0 ? (
              <Typography.Text type="secondary">
                {t('mcp.servers.pendingCount', { count: row.pendingToolCount })}
              </Typography.Text>
            ) : null}
            {row.missingToolCount > 0 ? (
              <Typography.Text type="secondary">
                {t('mcp.servers.missingCount', { count: row.missingToolCount })}
              </Typography.Text>
            ) : null}
          </span>
        );
      },
    },
    {
      title: t('mcp.servers.column.updated'),
      dataIndex: 'updatedAtEpochMillis',
      key: 'updatedAtEpochMillis',
      width: 180,
      render: (at: number) => when(at),
    },
    {
      title: t('system.column.actions'),
      key: 'actions',
      width: 360,
      render: (_, row) => (
        <Flex vertical gap={6} align="start">
          <Space size={4} wrap className="lp-mcp-actions">
            <Button
              size="small"
              icon={<EditOutlined aria-hidden="true" />}
              onClick={() => onEdit(row)}
            >
              {t('common.edit')}
            </Button>
            <Button size="small" onClick={() => onTest(row)} loading={busyId === row.id}>
              {t('mcp.action.test')}
            </Button>
            <Button
              size="small"
              icon={<ToolOutlined aria-hidden="true" />}
              onClick={() => onOpenTools(row)}
            >
              {t('mcp.servers.tools')}
            </Button>
            <Button size="small" onClick={() => onSync(row)} loading={busyId === row.id}>
              {t('mcp.servers.sync')}
            </Button>
            <Popconfirm
              title={
                row.enabled
                  ? t('mcp.servers.disable.confirmTitle')
                  : t('mcp.servers.enable.confirmTitle')
              }
              description={row.enabled ? t('mcp.servers.disable.body') : undefined}
              okText={row.enabled ? t('mcp.servers.disable') : t('mcp.servers.enable')}
              cancelText={t('common.cancel')}
              onConfirm={() => onToggleEnabled(row)}
            >
              <Button size="small" disabled={busyId === row.id}>
                {row.enabled ? t('mcp.servers.disable') : t('mcp.servers.enable')}
              </Button>
            </Popconfirm>
            <Popconfirm
              title={t('mcp.servers.delete.confirmTitle', { name: row.name })}
              description={t('mcp.servers.delete.confirmBody')}
              okText={t('common.delete')}
              okButtonProps={{ danger: true }}
              cancelText={t('common.cancel')}
              onConfirm={() => onRemove(row)}
            >
              <Button
                size="small"
                danger
                icon={<DeleteOutlined aria-hidden="true" />}
                disabled={busyId === row.id}
              >
                {t('common.delete')}
              </Button>
            </Popconfirm>
          </Space>
          {tested[row.id] ? (
            <Typography.Text
              type={tested[row.id]?.ok ? 'success' : 'warning'}
              role="status"
              aria-live="polite"
            >
              {t('mcp.servers.testResult', {
                category: t(TEST_CATEGORY_KEYS[tested[row.id]?.category ?? 'UNREACHABLE']),
                count: tested[row.id]?.toolCount ?? '—',
              })}
            </Typography.Text>
          ) : null}
          {synced[row.id] ? (
            <Typography.Text type="secondary" role="status" aria-live="polite">
              {synced[row.id]}
            </Typography.Text>
          ) : null}
        </Flex>
      ),
    },
  ];
}
