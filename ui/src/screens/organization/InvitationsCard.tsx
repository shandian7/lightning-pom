// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { MailOutlined, ReloadOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Flex, Form, Space, Typography } from 'antd';
import { ReadableTable } from '../../components/ReadableTable';
import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  createInvitation,
  isFailure,
  listInvitations,
  revokeInvitation,
  type CreatedInvitation,
  type Invitation,
  type Page,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { PageBar } from '../../components/PageBar';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import { useReadFailure } from '../../hooks/useReadFailure';
import { invitationColumns } from './invitationColumns';
import { InvitationCreateModal, InvitationIssuedModal } from './InvitationModals';

/**
 * The invitations waiting in this tenant, and the one dialog that ever shows a secret.
 *
 * <p>The card is the second reader of an OWNER-only surface, next to the roster: an invitation names who is
 * about to become what here. The secret is shown once, inside the dialog that follows creation, and never
 * appears in the table - the list has ids, names, roles and deadlines, which is everything an inviter needs
 * after they have sent the link.
 */
export function InvitationsCard() {
  const onReadFailure = useReport('org-invitations');
  const onWrite = useReport('org-invitation-write');
  const [rows, setRows] = useState<Page<Invitation> | null>(null);
  const [readFailure, setReadFailure] = useReadFailure();
  const [loading, setLoading] = useState(true);
  const [revoking, setRevoking] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [creating, setCreating] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [issued, setIssued] = useState<CreatedInvitation | null>(null);
  const [form] = Form.useForm<{
    loginName: string;
    displayName?: string;
    roles: string[];
    ttlHours: number;
  }>();

  const [pageNo, setPageNo] = useState(1);
  const [pageSize, setPageSize] = useState(DEFAULT_PAGE_SIZE);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listInvitations(pageNo, pageSize);
    if (isFailure(answer)) {
      setReadFailure(answer);
      onReadFailure(escalatedFailure([answer]));
    } else {
      setRows(answer);
      setReadFailure(null);
      onReadFailure(null);
    }
    setLoading(false);
  }, [onReadFailure, pageNo, pageSize, setReadFailure]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const onCreate = useCallback(
    async (values: {
      loginName: string;
      displayName?: string;
      roles: string[];
      ttlHours: number;
    }) => {
      setSubmitting(true);
      const answer = await createInvitation({
        loginName: values.loginName.trim(),
        ...(values.displayName?.trim() ? { displayName: values.displayName.trim() } : {}),
        roles: values.roles,
        ttlHours: values.ttlHours,
      });
      setSubmitting(false);
      if (isFailure(answer)) {
        onWrite(answer);
        return;
      }
      onWrite(null);
      setCreating(false);
      form.resetFields();
      setIssued(answer);
      void reload();
    },
    [form, onWrite, reload],
  );

  const onRevoke = useCallback(
    async (row: Invitation) => {
      setRevoking(row.id);
      const answer = await revokeInvitation(row.id);
      setRevoking(null);
      if (answer !== true) {
        onWrite(answer);
        return;
      }
      onWrite(null);
      setNotice(t('org.invitations.revoked'));
      void reload();
    },
    [onWrite, reload],
  );

  // The link is the same document plus a query parameter, resolved against wherever this console is
  // served: `origin + '/?code='` dropped a deployment's own path prefix and produced a dead link.
  const inviteLink =
    issued === null
      ? ''
      : new URL(`?code=${encodeURIComponent(issued.code)}`, window.location.href).toString();

  const copyLink = useCallback(async () => {
    try {
      await navigator.clipboard.writeText(inviteLink);
      onWrite(null);
      setNotice(t('org.invitations.copied'));
    } catch {
      // A refused clipboard is a fact the operator needs: the link is still in the field, and the alert
      // says to select it by hand instead of leaving the copy button looking successful or dead.
      onWrite({
        kind: 'unknown',
        code: null,
        message: { key: 'org.invitations.copyFailed' },
      });
    }
  }, [inviteLink, onWrite]);

  const columns = useMemo(() => invitationColumns({ revoking, onRevoke }), [revoking, onRevoke]);

  return (
    <Card
      title={
        <Space size={8}>
          <MailOutlined />
          {t('org.invitations.title')}
        </Space>
      }
      extra={
        <Space size={8}>
          <Button
            size="small"
            icon={<ReloadOutlined />}
            loading={loading}
            onClick={() => void reload()}
          >
            {t('common.refresh')}
          </Button>
          <Can button="org.invite">
            <Button size="small" type="primary" onClick={() => setCreating(true)}>
              {t('org.invitations.create')}
            </Button>
          </Can>
        </Space>
      }
    >
      <Flex vertical gap={12}>
        <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-0)' }}>
          {t('org.invitations.explainer')}
        </Typography.Paragraph>
        {notice !== null ? (
          <Alert type="success" showIcon closable title={notice} onClose={() => setNotice(null)} />
        ) : null}
        <InlineFailures failures={[readFailure]} onRetry={() => void reload()} />
        <ReadableTable<Invitation>
          tableId="org-invitations"
          rowKey="id"
          size="small"
          columns={columns}
          reading={rows?.records ?? null}
          loading={loading && rows === null}
          unreadText={t('org.invitations.unread')}
          pagination={false}
          emptyText={t('org.invitations.empty')}
          scroll={{ x: 'max-content' }}
          toolbarExtra={
            <PageBar
              page={rows}
              marginTop={0}
              onChange={(current, size) => {
                setPageNo(current);
                setPageSize(size);
              }}
            />
          }
        />
      </Flex>

      <InvitationCreateModal
        open={creating}
        submitting={submitting}
        form={form}
        onCancel={() => setCreating(false)}
        onOk={() => form.submit()}
        onFinish={(values) => void onCreate(values)}
      />
      <InvitationIssuedModal
        issued={issued}
        inviteLink={inviteLink}
        onClose={() => setIssued(null)}
        onCopy={() => void copyLink()}
      />
    </Card>
  );
}
