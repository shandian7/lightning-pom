// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { DeleteOutlined, EditOutlined } from '@ant-design/icons';
import { Button, Popconfirm, Space, Switch, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import type {
  PipelineChainOnBusy,
  PipelineChainOnStatus,
  PipelineChainView,
  PipelineGrantView,
} from '../../api/api';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import { formatDurationSeconds } from '../../utils/time';
import { onBusyKey, runStatusKey, statusColor } from './i18n/labels';

export function chainColumns(params: {
  definitionName: (id: string) => string;
  grantFor: (chain: PipelineChainView) => PipelineGrantView | null;
  grantState: (grant: PipelineGrantView) => { color: string; label: string };
  busy: boolean;
  toggle: (chain: PipelineChainView) => void | Promise<void>;
  open: (chain: PipelineChainView | 'new') => void;
  remove: (chain: PipelineChainView) => void | Promise<void>;
}): TableProps<PipelineChainView>['columns'] {
  const { definitionName, grantFor, grantState, busy, toggle, open, remove } = params;
  return [
    {
      title: t('pipelines.chains.downstream'),
      key: 'downstream',
      render: (_: unknown, chain: PipelineChainView) =>
        definitionName(chain.downstreamDefinitionId),
    },
    {
      title: t('pipelines.chains.counterparty'),
      key: 'counterparty',
      render: (_: unknown, chain: PipelineChainView) => {
        if (!chain.grantId) return <Tag>{t('pipelines.chains.sameTenant')}</Tag>;
        const grant = grantFor(chain);
        return (
          <Space wrap size={4}>
            <Tag color="blue">{t('pipelines.chains.crossTenant')}</Tag>
            <Typography.Text code>{grant?.counterpartyTenantId ?? chain.grantId}</Typography.Text>
          </Space>
        );
      },
    },
    {
      title: t('pipelines.chains.grantState'),
      key: 'grantState',
      render: (_: unknown, chain: PipelineChainView) => {
        const grant = grantFor(chain);
        if (!grant) return '—';
        const state = grantState(grant);
        return <Tag color={state.color}>{state.label}</Tag>;
      },
    },
    {
      title: t('pipelines.chains.onStatus'),
      dataIndex: 'onStatus',
      key: 'onStatus',
      render: (status: PipelineChainOnStatus) => (
        <Tag color={statusColor(status)}>{t(runStatusKey(status))}</Tag>
      ),
    },
    {
      title: t('pipelines.chains.onBusy'),
      dataIndex: 'onBusy',
      key: 'onBusy',
      render: (value: PipelineChainOnBusy) => t(onBusyKey(value)),
    },
    {
      title: t('pipelines.chains.ttl'),
      dataIndex: 'queueTtlSeconds',
      key: 'queueTtlSeconds',
      render: (value: number) => formatDurationSeconds(value),
    },
    {
      title: t('pipelines.enabled'),
      dataIndex: 'enabled',
      key: 'enabled',
      render: (_: unknown, chain: PipelineChainView) => (
        <Can action="MANAGE_PIPELINE_CHAINS">
          <Switch checked={chain.enabled} disabled={busy} onChange={() => void toggle(chain)} />
        </Can>
      ),
    },
    {
      title: t('common.actions'),
      key: 'actions',
      render: (_: unknown, chain: PipelineChainView) => (
        <Can action="MANAGE_PIPELINE_CHAINS">
          <Space>
            <Button
              icon={<EditOutlined />}
              aria-label={t('common.edit')}
              onClick={() => open(chain)}
            />
            <Popconfirm
              title={t('pipelines.deleteNamedConfirm', {
                name: definitionName(chain.downstreamDefinitionId),
              })}
              onConfirm={() => void remove(chain)}
            >
              <Button danger icon={<DeleteOutlined />} aria-label={t('common.delete')} />
            </Popconfirm>
          </Space>
        </Can>
      ),
    },
  ];
}
