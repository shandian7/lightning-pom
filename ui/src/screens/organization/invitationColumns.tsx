// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Popconfirm, Space, Tag } from 'antd';
import type { TableProps } from 'antd';
import type { Invitation } from '../../api/api';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';

/** Invitation table columns: invitee, roles, deadlines and the revoke action. */
export function invitationColumns(input: {
  revoking: string | null;
  onRevoke: (row: Invitation) => void;
}): TableProps<Invitation>['columns'] {
  const { revoking, onRevoke } = input;
  return [
    { title: t('org.invitations.loginName'), dataIndex: 'loginName', key: 'loginName' },
    { title: t('org.invitations.displayName'), dataIndex: 'displayName', key: 'displayName' },
    {
      title: t('org.invitations.roles'),
      dataIndex: 'roles',
      key: 'roles',
      render: (roles: string[]) => (
        <Space size={4} wrap>
          {roles.map((role) => (
            <Tag key={role}>{role}</Tag>
          ))}
        </Space>
      ),
    },
    {
      title: t('org.invitations.createdAt'),
      dataIndex: 'createdAtEpochMillis',
      key: 'createdAt',
      render: when,
    },
    {
      title: t('org.invitations.expiresAt'),
      dataIndex: 'expiresAtEpochMillis',
      key: 'expiresAt',
      render: (value: string, row: Invitation) => (
        <Space size={6}>
          <span>{when(value)}</span>
          {row.expired ? <Tag color="red">{t('org.invitations.expired')}</Tag> : null}
        </Space>
      ),
    },
    {
      title: t('common.actions'),
      key: 'actions',
      width: 110,
      render: (_: unknown, row: Invitation) => (
        <Popconfirm
          title={t('org.invitations.revokeConfirmTitle')}
          description={t('org.invitations.revokeConfirmBody')}
          okText={t('org.invitations.revoke')}
          cancelText={t('common.rethink')}
          onConfirm={() => void onRevoke(row)}
        >
          <Button size="small" danger loading={revoking === row.id}>
            {t('org.invitations.revoke')}
          </Button>
        </Popconfirm>
      ),
    },
  ];
}
