// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Popconfirm, Space, Tag } from 'antd';
import type { TableProps } from 'antd';
import type { PipelineTemplateShareState, PipelineTemplateShareView } from '../../api/api';
import { IdentifierText } from '../../components/IdentifierText';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';

export function stateOf(share: PipelineTemplateShareView): PipelineTemplateShareState {
  if (!share.enabled) return 'REVOKED';
  if (share.expiresAtEpochMillis != null && share.expiresAtEpochMillis <= Date.now()) {
    return 'EXPIRED';
  }
  return share.approved ? 'APPROVED' : 'PENDING';
}

export function shareColumns(params: {
  direction: 'INBOUND' | 'OUTBOUND';
  busy: string | null;
  act: (share: PipelineTemplateShareView, action: 'approve' | 'revoke') => void | Promise<void>;
}): TableProps<PipelineTemplateShareView>['columns'] {
  const { direction, busy, act } = params;
  return [
    {
      title: t('pipelines.shares.template'),
      dataIndex: 'templateId',
      key: 'templateId',
      // The template's name leads; the id stays one hover and one click away for the ticket it gets quoted in.
      render: (value: string, row: PipelineTemplateShareView) => (
        <IdentifierText id={value} label={row.templateName} copyable />
      ),
    },
    {
      title: t('pipelines.shares.counterparty'),
      key: 'counterparty',
      render: (_: unknown, row: PipelineTemplateShareView) => {
        // Whoever the other side is, the name leads when this deployment knows it.
        const inbound = direction === 'INBOUND';
        const tenant = inbound ? row.tenantId : row.granteeTenantId;
        const name = inbound ? row.tenantName : row.granteeTenantName;
        return <IdentifierText id={tenant} label={name} copyable />;
      },
    },
    {
      title: t('pipelines.shares.scopes'),
      key: 'scopes',
      render: (_: unknown, row: PipelineTemplateShareView) =>
        row.scopes.map((scope) => <Tag key={scope}>{t(`pipelines.shares.scope.${scope}`)}</Tag>),
    },
    {
      title: t('pipelines.shares.state'),
      key: 'state',
      render: (_: unknown, row: PipelineTemplateShareView) => {
        const state = stateOf(row);
        const colour =
          state === 'APPROVED'
            ? 'green'
            : state === 'PENDING'
              ? 'gold'
              : state === 'EXPIRED'
                ? 'orange'
                : 'red';
        return <Tag color={colour}>{t(`pipelines.shares.state.${state}`)}</Tag>;
      },
    },
    {
      title: t('pipelines.shares.expires'),
      key: 'expires',
      render: (_: unknown, row: PipelineTemplateShareView) =>
        row.expiresAtEpochMillis == null
          ? '—'
          : new Date(row.expiresAtEpochMillis).toLocaleString(),
    },
    {
      title: t('common.actions'),
      key: 'actions',
      render: (_: unknown, row: PipelineTemplateShareView) => {
        const state = stateOf(row);
        return (
          <Can action="MANAGE_PIPELINE_TEMPLATES">
            <Space wrap>
              {direction === 'INBOUND' && state === 'PENDING' ? (
                <Popconfirm
                  title={t('pipelines.shares.approveConfirm')}
                  description={t('pipelines.shares.approveConfirmBody')}
                  okText={t('pipelines.shares.approve')}
                  cancelText={t('common.rethink')}
                  onConfirm={() => void act(row, 'approve')}
                >
                  <Button type="primary" loading={busy === row.id}>
                    {t('pipelines.shares.approve')}
                  </Button>
                </Popconfirm>
              ) : null}
              {state === 'PENDING' || state === 'APPROVED' ? (
                <Popconfirm
                  title={t('pipelines.shares.revokeConfirm')}
                  description={t('pipelines.shares.revokeConfirmBody')}
                  okText={t('pipelines.shares.revoke')}
                  cancelText={t('common.rethink')}
                  okButtonProps={{ danger: true }}
                  onConfirm={() => void act(row, 'revoke')}
                >
                  <Button danger loading={busy === row.id}>
                    {t('pipelines.shares.revoke')}
                  </Button>
                </Popconfirm>
              ) : null}
            </Space>
          </Can>
        );
      },
    },
  ];
}
