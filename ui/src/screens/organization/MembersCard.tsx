// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ReloadOutlined, TeamOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Space, Typography } from 'antd';
import { ReadableTable } from '../../components/ReadableTable';
import { PageBar } from '../../components/PageBar';
import { FailureAlert } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { shouldEscalate } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { FormerMembersCard } from './FormerMembersCard';
import { MemberGrantCard } from './MemberGrantCard';
import { ResetPasswordModal, RolesModal, UnbindOidcModal } from './MemberModals';
import { useMembersCard } from './useMembersCard';

export function MembersCard(props: { epoch: number }) {
  const {
    members,
    former,
    readFailures,
    loading,
    acting,
    notice,
    setNotice,
    writeFailure,
    setWriteFailure,
    grantForm,
    resetTarget,
    setResetTarget,
    unbindTarget,
    setUnbindTarget,
    roleTarget,
    setRoleTarget,
    roleBusy,
    roleOptions,
    selectedRoleIds,
    setSelectedRoleIds,
    reload,
    onGrant,
    saveRoles,
    onReset,
    onUnbind,
    columns,
    setPageNo,
    setPageSize,
  } = useMembersCard(props.epoch);

  return (
    <Card
      title={
        <Space size={8}>
          <TeamOutlined />
          {t('org.members.title')}
        </Space>
      }
      extra={
        <Button
          size="small"
          icon={<ReloadOutlined />}
          loading={loading}
          onClick={() => void reload()}
        >
          {t('common.refresh')}
        </Button>
      }
    >
      <Typography.Paragraph type="secondary">{t('org.members.ownerOnly')}</Typography.Paragraph>
      {notice !== null ? (
        <Alert
          type="success"
          showIcon
          closable
          title={notice}
          style={{ marginBottom: 'var(--lp-space-3)' }}
          onClose={() => setNotice(null)}
        />
      ) : null}
      {writeFailure !== null && !shouldEscalate(writeFailure) ? (
        <div style={{ marginBottom: 'var(--lp-space-3)' }}>
          <FailureAlert failure={writeFailure} onClose={() => setWriteFailure(null)} />
        </div>
      ) : null}
      <InlineFailures failures={[readFailures.members]} onRetry={() => void reload()} />
      <ReadableTable
        tableId="org-members"
        rowKey="id"
        size="small"
        pagination={false}
        loading={loading}
        scroll={{ x: 'max-content' }}
        columns={columns}
        reading={members?.records ?? null}
        unreadText={t('org.members.unread')}
        emptyText={t('org.noMembers')}
        toolbarExtra={
          <PageBar
            page={members}
            marginTop={0}
            onChange={(current, size) => {
              setPageNo(current);
              setPageSize(size);
            }}
          />
        }
      />

      <MemberGrantCard form={grantForm} acting={acting} former={former} onGrant={onGrant} />

      <InlineFailures failures={[readFailures.former]} onRetry={() => void reload()} />
      <FormerMembersCard
        former={former}
        onFill={(row) =>
          grantForm.setFieldsValue({
            mode: 'userId',
            userId: row.id,
            loginName: undefined,
            roles: ['OBSERVER'],
          })
        }
      />

      <ResetPasswordModal
        target={resetTarget}
        acting={acting}
        onSubmit={(values) => void onReset(values)}
        onClose={() => setResetTarget(null)}
      />
      <UnbindOidcModal
        target={unbindTarget}
        acting={acting}
        onSubmit={(values) => void onUnbind(values)}
        onClose={() => setUnbindTarget(null)}
      />
      <RolesModal
        target={roleTarget}
        busy={roleBusy}
        options={roleOptions}
        selected={selectedRoleIds}
        onSelected={setSelectedRoleIds}
        onSave={() => void saveRoles()}
        onClose={() => setRoleTarget(null)}
      />
    </Card>
  );
}
