// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Space, Tag } from 'antd';
import type { TableProps } from 'antd';
import type { Agent } from '../../api/api';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';

export function agentsColumns(params: {
  onOpen: (row: Agent) => void;
}): TableProps<Agent>['columns'] {
  const { onOpen } = params;
  return [
    { title: t('common.name'), dataIndex: 'name', key: 'name' },
    {
      title: t('common.version'),
      dataIndex: 'agentVersion',
      key: 'agentVersion',
      render: (v: string | null, agent) => (
        <Space size={4} wrap>
          {v ?? '—'}
          {agent.versionMatches === false ? (
            <Tag color="red">{t('agents.versionMismatch')}</Tag>
          ) : null}
        </Space>
      ),
    },
    {
      title: t('common.lastHeartbeat'),
      dataIndex: 'lastSeenAtEpochMillis',
      key: 'lastSeenAt',
      render: (v: string | null) => when(v),
    },
    {
      title: t('common.status'),
      dataIndex: 'revokedAtEpochMillis',
      key: 'revokedAt',
      render: (_: string | null, row: Agent) =>
        row.revokedAtEpochMillis !== null ? (
          <Tag>{t('common.revokedAt', { at: when(row.revokedAtEpochMillis) })}</Tag>
        ) : (
          <Tag color="green">{t('common.active')}</Tag>
        ),
    },
    {
      title: t('common.actions'),
      key: 'open',
      render: (_: unknown, row: Agent) => (
        <Button
          size="small"
          onClick={() => onOpen(row)}
          disabled={row.revokedAtEpochMillis !== null}
        >
          {t('agents.open')}
        </Button>
      ),
    },
  ];
}
