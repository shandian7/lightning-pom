// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Popconfirm, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import type { Agent, ScriptTriggerState, ScriptTriggerView } from '../../api/api';
import { IdentifierText } from '../../components/IdentifierText';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';

function StateTag(props: { state: ScriptTriggerState }) {
  const colour =
    props.state === 'ACTIVE' ? 'green' : props.state === 'EXPIRED' ? 'orange' : undefined;
  const label = {
    ACTIVE: t('scripts.triggers.state.active'),
    EXPIRED: t('scripts.triggers.state.expired'),
    REVOKED: t('scripts.triggers.state.revoked'),
  }[props.state];
  return <Tag {...(colour === undefined ? {} : { color: colour })}>{label}</Tag>;
}

export function triggerColumns(params: {
  agents: Agent[];
  busy: string | null;
  onRevoke: (trigger: ScriptTriggerView) => void | Promise<void>;
}): TableProps<ScriptTriggerView>['columns'] {
  const { agents, busy, onRevoke } = params;
  return [
    { title: t('common.name'), dataIndex: 'name', key: 'name', width: 160 },
    {
      title: t('scripts.triggers.prefix'),
      dataIndex: 'tokenPrefix',
      key: 'tokenPrefix',
      width: 140,
      render: (value: string) => <Typography.Text code>{value}…</Typography.Text>,
    },
    {
      title: t('scripts.triggers.agent'),
      dataIndex: 'agentId',
      key: 'agentId',
      width: 200,
      render: (id: string) => (
        <IdentifierText id={id} label={agents.find((agent) => agent.id === id)?.name} copyable />
      ),
    },
    // ux-allow UX005: StateTag renders the translated trigger state
    {
      title: t('common.status'),
      dataIndex: 'state',
      key: 'state',
      width: 110,
      render: (value: ScriptTriggerState) => <StateTag state={value} />,
    },
    {
      title: t('scripts.triggers.interval'),
      dataIndex: 'minIntervalSeconds',
      key: 'minIntervalSeconds',
      width: 120,
      render: (value: number) => t('scripts.triggers.intervalValue', { count: value }),
    },
    {
      title: t('scripts.triggers.lastUsedAt'),
      dataIndex: 'lastUsedAtEpochMillis',
      key: 'lastUsedAt',
      width: 180,
      render: (value: string | null) => (value === null ? t('common.empty') : when(value)),
    },
    {
      title: t('common.actions'),
      key: 'actions',
      width: 110,
      render: (_: unknown, trigger: ScriptTriggerView) =>
        trigger.state === 'REVOKED' ? null : (
          <Popconfirm
            title={t('scripts.triggers.revokeConfirmTitle')}
            description={t('scripts.triggers.revokeConfirmBody')}
            okText={t('scripts.triggers.revoke')}
            cancelText={t('common.rethink')}
            onConfirm={() => void onRevoke(trigger)}
          >
            <Button size="small" danger loading={busy === `revoke:${trigger.id}`}>
              {t('scripts.triggers.revoke')}
            </Button>
          </Popconfirm>
        ),
    },
  ];
}
