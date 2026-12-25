// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Popconfirm, Space, Tag } from 'antd';
import type { TableProps } from 'antd';
import { useMemo } from 'react';
import type { PipelineGrantDirection, PipelineGrantScope, PipelineGrantView } from '../../api/api';
import { Can } from '../../permissions/PermissionProvider';
import { IdentifierText } from '../../components/IdentifierText';
import { t } from '../../i18n/i18n';
import { grantDirectionKey, grantScopeKey } from './i18n/labels';

function grantStateKey(
  grant: PipelineGrantView,
):
  | 'pipelines.grants.revoked'
  | 'pipelines.grants.expired'
  | 'pipelines.grants.approved'
  | 'pipelines.grants.pending' {
  if (!grant.enabled) return 'pipelines.grants.revoked';
  if (grant.expiresAtEpochMillis != null && grant.expiresAtEpochMillis <= Date.now()) {
    return 'pipelines.grants.expired';
  }
  return grant.approved ? 'pipelines.grants.approved' : 'pipelines.grants.pending';
}

function timeText(epochMillis: number | null): string {
  return epochMillis === null ? '—' : new Date(epochMillis).toLocaleString();
}

/** Columns for the tenant-side grant table. */
export function useGrantColumns(args: {
  busy: string | null;
  act: (grant: PipelineGrantView, action: 'approve' | 'revoke') => Promise<void>;
}): TableProps<PipelineGrantView>['columns'] {
  const { busy, act } = args;
  return useMemo(
    () => [
      {
        title: t('pipelines.grants.direction'),
        dataIndex: 'direction',
        key: 'direction',
        render: (value: PipelineGrantDirection) => <Tag>{t(grantDirectionKey(value))}</Tag>,
      },
      {
        // The name rides beside the id and is only ever read for a pair this grant already names; when the
        // other side has not approved yet (or the definition is gone) the short id is what remains.
        title: t('pipelines.grants.counterparty'),
        dataIndex: 'counterpartyTenantId',
        key: 'counterpartyTenantId',
        width: 180,
        render: (value: string, grant: PipelineGrantView) => (
          <IdentifierText id={value} label={grant.counterpartyTenantName} />
        ),
      },
      {
        title: t('pipelines.grants.upstream'),
        dataIndex: 'upstreamDefinitionId',
        key: 'upstreamDefinitionId',
        width: 220,
        render: (value: string, grant: PipelineGrantView) => (
          <IdentifierText id={value} label={grant.upstreamDefinitionName} />
        ),
      },
      {
        title: t('pipelines.grants.downstream'),
        dataIndex: 'downstreamDefinitionId',
        key: 'downstreamDefinitionId',
        width: 220,
        render: (value: string, grant: PipelineGrantView) => (
          <IdentifierText id={value} label={grant.downstreamDefinitionName} />
        ),
      },
      {
        title: t('pipelines.grants.scopes'),
        dataIndex: 'scopes',
        key: 'scopes',
        render: (values: PipelineGrantScope[]) => (
          <Space wrap size={4}>
            {values.map((scope) => (
              <Tag key={scope}>{t(grantScopeKey(scope))}</Tag>
            ))}
          </Space>
        ),
      },
      {
        title: t('common.status'),
        key: 'state',
        render: (_: unknown, grant: PipelineGrantView) => {
          const state = grantStateKey(grant);
          return (
            <Tag
              color={
                state === 'pipelines.grants.approved'
                  ? 'green'
                  : state === 'pipelines.grants.pending'
                    ? 'orange'
                    : 'red'
              }
            >
              {t(state)}
            </Tag>
          );
        },
      },
      {
        title: t('pipelines.grants.expires'),
        dataIndex: 'expiresAtEpochMillis',
        key: 'expiresAtEpochMillis',
        render: (value: number | null) => timeText(value),
      },
      {
        title: t('common.actions'),
        key: 'actions',
        render: (_: unknown, grant: PipelineGrantView) => (
          <Can action="MANAGE_PIPELINE_GRANTS">
            <Space>
              {grant.direction === 'INBOUND' && grant.enabled && !grant.approved ? (
                <Button loading={busy === grant.id} onClick={() => void act(grant, 'approve')}>
                  {t('pipelines.grants.approve')}
                </Button>
              ) : null}
              {grant.enabled ? (
                <Popconfirm
                  title={t('pipelines.grant.revokeConfirm')}
                  description={t('pipelines.grant.revokeBody')}
                  okText={t('pipelines.grants.revoke')}
                  cancelText={t('common.rethink')}
                  okButtonProps={{ danger: true }}
                  onConfirm={() => void act(grant, 'revoke')}
                >
                  <Button danger loading={busy === grant.id}>
                    {t('pipelines.grants.revoke')}
                  </Button>
                </Popconfirm>
              ) : null}
            </Space>
          </Can>
        ),
      },
    ],
    [t, grantDirectionKey, grantScopeKey, grantStateKey, timeText, busy, act],
  );
}
