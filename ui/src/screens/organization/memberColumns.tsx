// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Popconfirm, Space, Tag } from 'antd';
import type { TableProps } from 'antd';
import {
  resetMemberMfa,
  revokeMembership,
  setAccountStatus,
  type Failure,
  type Member,
} from '../../api/api';
import { IdentifierText } from '../../components/IdentifierText';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';

/** The write runner the card owns, passed through so the column bodies keep their busy keys and notices. */
export type MemberAct = (
  key: string,
  work: () => Promise<true | Failure>,
  done: string,
) => Promise<boolean>;

/**
 * The roster's columns. The action column is wide by design: every operator write on a member - roles,
 * revoke, disable, password, MFA, OIDC - reads from this one row, so the buttons live where the row is.
 */
export function memberColumns(handlers: {
  acting: string | null;
  roleBusy: boolean;
  roleTargetId: string | null;
  act: MemberAct;
  onOpenRoles: (row: Member) => void;
  onResetPassword: (row: Member) => void;
  onUnbindOidc: (row: Member) => void;
}): NonNullable<TableProps<Member>['columns']> {
  const { acting, act } = handlers;
  return [
    { title: t('org.members.loginName'), dataIndex: 'loginName', key: 'loginName' },
    { title: t('org.members.displayName'), dataIndex: 'displayName', key: 'displayName' },
    {
      title: t('org.roles'),
      dataIndex: 'roles',
      key: 'roles',
      render: (value: string[]) => (
        <Space size={4} wrap>
          {value.map((role) => (
            <Tag key={role} variant="filled">
              {role}
            </Tag>
          ))}
        </Space>
      ),
    },
    {
      title: t('common.status'),
      key: 'status',
      render: (_: unknown, row: Member) => (
        <Space size={4} wrap>
          <Tag color={row.status === 'ACTIVE' ? 'green' : 'default'}>
            {row.status === 'ACTIVE' ? t('org.members.active') : t('org.members.disabled')}
          </Tag>
          {row.passwordChangeRequired ? (
            <Tag color="orange">{t('account.owingPasswordChange')}</Tag>
          ) : null}
          {row.mfaEnrolled ? <Tag color="blue">{t('mfa.memberEnrolled')}</Tag> : null}
        </Space>
      ),
    },
    {
      title: t('org.members.id'),
      dataIndex: 'id',
      key: 'id',
      width: 180,
      render: (value: string) => <IdentifierText id={value} copyable />,
    },
    {
      title: t('common.actions'),
      key: 'actions',
      // Six actions fit on two wrapped lines at this width; 480 made the row wider than the card's
      // usable measure and forced a horizontal scrollbar on a desktop.
      width: 320,
      render: (_: unknown, row: Member) => (
        <Space size={4} wrap>
          <Can button="org.roles">
            <Button
              size="small"
              loading={handlers.roleBusy && handlers.roleTargetId === row.id}
              onClick={() => handlers.onOpenRoles(row)}
            >
              {t('org.members.roles')}
            </Button>
          </Can>
          <Popconfirm
            title={t('org.members.revokeConfirmTitle')}
            description={t('org.members.revokeConfirmBody')}
            okText={t('org.members.revokeOk')}
            cancelText={t('common.rethink')}
            onConfirm={() =>
              void act(
                `revoke:${row.id}`,
                () => revokeMembership(row.id, row.roles),
                t('org.members.revoked'),
              )
            }
          >
            <Button
              size="small"
              danger
              disabled={row.roles.length === 0}
              loading={acting === `revoke:${row.id}`}
            >
              {t('org.members.revoke')}
            </Button>
          </Popconfirm>
          <Popconfirm
            title={t('org.members.disableConfirmTitle')}
            description={t('org.members.disableConfirmBody')}
            okText={row.status === 'ACTIVE' ? t('org.members.disable') : t('org.members.enable')}
            cancelText={t('common.rethink')}
            onConfirm={() =>
              void act(
                `status:${row.id}`,
                () => setAccountStatus(row.id, row.status !== 'ACTIVE'),
                t('org.members.statusChanged'),
              )
            }
          >
            <Button size="small" loading={acting === `status:${row.id}`}>
              {row.status === 'ACTIVE' ? t('org.members.disable') : t('org.members.enable')}
            </Button>
          </Popconfirm>
          <Button size="small" onClick={() => handlers.onResetPassword(row)}>
            {t('org.members.resetPassword')}
          </Button>
          {row.mfaEnrolled ? (
            <Popconfirm
              title={t('mfa.memberResetTitle')}
              description={t('mfa.memberResetBody')}
              okText={t('mfa.memberReset')}
              cancelText={t('common.rethink')}
              onConfirm={() =>
                void act(`mfa:${row.id}`, () => resetMemberMfa(row.id), t('mfa.memberResetDone'))
              }
            >
              <Button size="small" loading={acting === `mfa:${row.id}`}>
                {t('mfa.memberReset')}
              </Button>
            </Popconfirm>
          ) : null}
          <Button size="small" onClick={() => handlers.onUnbindOidc(row)}>
            {t('org.members.oidcUnbind')}
          </Button>
        </Space>
      ),
    },
  ];
}
