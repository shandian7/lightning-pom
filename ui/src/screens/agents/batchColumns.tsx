// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button } from 'antd';
import type { TableProps } from 'antd';
import type { Agent, CommandBatchTarget, CommandBatchView } from '../../api/api';
import { when } from '../../utils/time';
import { EnumTag } from '../../components/EnumTag';
import { IdentifierText } from '../../components/IdentifierText';
import { t } from '../../i18n/i18n';

export function batchTargetColumns(agents: Agent[]): TableProps<CommandBatchTarget>['columns'] {
  return [
    {
      title: t('batch.targetAgent'),
      dataIndex: 'agentId',
      key: 'agentId',
      render: (id: string) => (
        <IdentifierText id={id} label={agents.find((agent) => agent.id === id)?.name} copyable />
      ),
    },
    {
      title: t('batch.targetState'),
      dataIndex: 'state',
      key: 'state',
      render: (state: string) => <EnumTag domain="batchTargetState" value={state} />,
    },
    {
      title: t('batch.targetError'),
      dataIndex: 'error',
      key: 'error',
      render: (error: string | null) => error ?? '—',
    },
  ];
}

export function batchHistoryColumns(
  onOpen: (id: string) => void,
): TableProps<CommandBatchView>['columns'] {
  return [
    {
      title: t('batch.column.id'),
      dataIndex: 'id',
      key: 'id',
      render: (id: string) => <IdentifierText id={id} copyable />,
    },
    {
      title: t('batch.column.status'),
      dataIndex: 'status',
      key: 'status',
      render: (status: string) => <EnumTag domain="batchStatus" value={status} />,
    },
    {
      title: t('batch.column.targets'),
      dataIndex: 'targetCount',
      key: 'targetCount',
    },
    {
      title: t('batch.column.concurrency'),
      dataIndex: 'concurrency',
      key: 'concurrency',
    },
    {
      title: t('batch.column.variables'),
      key: 'variables',
      render: (_: unknown, row: CommandBatchView) =>
        `${row.variableCount ?? 0}/${row.secretCount ?? 0}`,
    },
    {
      title: t('batch.column.createdAt'),
      dataIndex: 'createdAtEpochMillis',
      key: 'createdAt',
      render: when,
    },
    {
      title: t('common.actions'),
      key: 'open',
      render: (_: unknown, row: CommandBatchView) => (
        <Button size="small" onClick={() => onOpen(row.id)}>
          {t('batch.view')}
        </Button>
      ),
    },
  ];
}
