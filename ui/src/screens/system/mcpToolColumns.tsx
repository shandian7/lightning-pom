// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { LockOutlined } from '@ant-design/icons';
import { Button, Flex, Popconfirm, Space, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import type { McpReviewStatus, McpRiskClass, McpToolView } from '../../api/api';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';
import { REVIEW_KEYS, RISK_KEYS, definitionChanged, statusColor } from './mcpToolModel';

export function mcpToolColumns(params: {
  busyToolId: string | null;
  onInspect: (tool: McpToolView) => void;
  review: (
    tool: McpToolView,
    decision: 'APPROVED' | 'BLOCKED',
    risk: McpRiskClass | null,
  ) => void | Promise<void>;
}): TableProps<McpToolView>['columns'] {
  const { busyToolId, onInspect, review } = params;
  return [
    {
      title: t('mcp.tools.column.name'),
      dataIndex: 'toolName',
      key: 'toolName',
      render: (name: string, row) => (
        <Space orientation="vertical" size={2} align="start">
          <Typography.Text strong className="lp-mcp-tool-name">
            {name}
          </Typography.Text>
          {!row.present ? <Tag>{t('mcp.tools.missing')}</Tag> : null}
          {definitionChanged(row) ? (
            <Tag color="orange">{t('mcp.tools.definitionChanged')}</Tag>
          ) : row.reviewStatus === 'PENDING' ? (
            <Tag color="gold">{t('mcp.tools.pendingDefinition')}</Tag>
          ) : null}
        </Space>
      ),
    },
    {
      title: t('mcp.tools.column.review'),
      dataIndex: 'reviewStatus',
      key: 'reviewStatus',
      width: 150,
      render: (status: McpReviewStatus, row) => (
        <Space size={4} wrap>
          <Tag color={statusColor(status)}>{t(REVIEW_KEYS[status])}</Tag>
          {row.riskClass ? (
            <Typography.Text type="secondary">{t(RISK_KEYS[row.riskClass])}</Typography.Text>
          ) : null}
        </Space>
      ),
    },
    {
      title: t('mcp.tools.column.updated'),
      dataIndex: 'updatedAtEpochMillis',
      key: 'updatedAtEpochMillis',
      width: 180,
      render: (at: number) => when(at),
    },
    {
      title: t('system.column.actions'),
      key: 'actions',
      width: 230,
      render: (_, row) => {
        const changed = definitionChanged(row);
        const write = row.riskClass === 'WRITE';
        const approve = (
          <Popconfirm
            title={t('mcp.tools.approve.confirmTitle')}
            description={t('mcp.tools.approve.confirmBody')}
            okText={t('mcp.tools.approve.confirmOk')}
            cancelText={t('common.cancel')}
            onConfirm={() => void review(row, 'APPROVED', 'READ_ONLY')}
          >
            <Button
              size="small"
              type="primary"
              ghost
              disabled={!row.present || write}
              loading={busyToolId === row.id}
            >
              {t(changed ? 'mcp.tools.reapprove' : 'mcp.tools.approve')}
            </Button>
          </Popconfirm>
        );
        return (
          <Flex vertical gap={6} align="start">
            <Space size={4} wrap className="lp-mcp-actions">
              <Button size="small" onClick={() => onInspect(row)}>
                {t('mcp.tools.inspect')}
              </Button>
              {row.reviewStatus === 'BLOCKED'
                ? approve
                : row.reviewStatus === 'APPROVED' && !changed
                  ? null
                  : approve}
              {row.reviewStatus === 'BLOCKED' ? null : (
                <Popconfirm
                  title={t('mcp.tools.block.confirmTitle')}
                  description={t('mcp.tools.block.confirmBody')}
                  okText={t('mcp.tools.block.confirmOk')}
                  cancelText={t('common.cancel')}
                  onConfirm={() => void review(row, 'BLOCKED', null)}
                >
                  <Button size="small" danger disabled={busyToolId === row.id}>
                    {t('mcp.tools.block')}
                  </Button>
                </Popconfirm>
              )}
            </Space>
            {write ? (
              <Typography.Text type="warning" className="lp-mcp-write-hint">
                <LockOutlined aria-hidden="true" /> {t('mcp.tools.writeUnavailable')}
              </Typography.Text>
            ) : null}
          </Flex>
        );
      },
    },
  ];
}
