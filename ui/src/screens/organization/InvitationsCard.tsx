import { MailOutlined, ReloadOutlined } from '@ant-design/icons';
import {
  Alert,
  Button,
  Card,
  Flex,
  Form,
  Input,
  InputNumber,
  Modal,
  Popconfirm,
  Select,
  Space,
  Tag,
  Typography,
} from 'antd';
import { ReadableTable } from '../../components/ReadableTable';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  TENANT_ROLES,
  createInvitation,
  isFailure,
  listInvitations,
  revokeInvitation,
  type CreatedInvitation,
  type Invitation,
  type Page,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { when } from '../../utils/time';
import { PageBar } from '../../components/PageBar';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import { useReadFailure } from '../../hooks/useReadFailure';

/**
 * The invitations waiting in this tenant, and the one dialog that ever shows a secret.
 *
 * <p>The card is the second reader of an OWNER-only surface, next to the roster: an invitation names who is
 * about to become what here. The secret is shown once, inside the dialog that follows creation, and never
 * appears in the table - the list has ids, names, roles and deadlines, which is everything an inviter needs
 * after they have sent the link.
 */
export function InvitationsCard(props: { report: Reporter }) {
  const onReadFailure = props.report('org-invitations');
  const onWrite = props.report('org-invitation-write');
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
        displayName: values.displayName?.trim() || undefined,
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

  const columns: TableProps<Invitation>['columns'] = useMemo(
    () => [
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
    ],
    [t, when, onRevoke, revoking],
  );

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

      <Modal
        open={creating}
        title={t('org.invitations.createTitle')}
        okText={t('org.invitations.create')}
        cancelText={t('common.rethink')}
        confirmLoading={submitting}
        onCancel={() => setCreating(false)}
        onOk={() => form.submit()}
        destroyOnHidden
      >
        <Typography.Paragraph type="secondary">
          {t('org.invitations.createExplainer')}
        </Typography.Paragraph>
        <Form
          form={form}
          layout="vertical"
          onFinish={onCreate}
          initialValues={{ roles: ['OPERATOR'], ttlHours: 72 }}
        >
          <Form.Item
            name="loginName"
            label={t('org.invitations.loginName')}
            rules={[{ required: true, message: t('org.accounts.needLoginName') }]}
          >
            <Input autoComplete="off" />
          </Form.Item>
          <Form.Item
            name="displayName"
            label={t('org.invitations.displayName')}
            rules={[{ required: true, message: t('org.accounts.needDisplayName') }]}
          >
            <Input autoComplete="off" />
          </Form.Item>
          <Form.Item name="roles" label={t('org.invitations.roles')} rules={[{ required: true }]}>
            <Select
              mode="multiple"
              options={TENANT_ROLES.map((role) => ({ value: role, label: role }))}
            />
          </Form.Item>
          <Form.Item
            name="ttlHours"
            label={t('org.invitations.ttlHours')}
            extra={t('org.invitations.ttlHint')}
            rules={[{ required: true }]}
          >
            <InputNumber min={1} max={168} style={{ width: 160 }} />
          </Form.Item>
        </Form>
      </Modal>

      <Modal
        open={issued !== null}
        title={t('org.invitations.secretTitle')}
        onCancel={() => setIssued(null)}
        onOk={() => setIssued(null)}
        okText={t('common.close')}
        cancelButtonProps={{ style: { display: 'none' } }}
      >
        <Typography.Paragraph type="secondary">
          {t('org.invitations.secretExplainer')}
        </Typography.Paragraph>
        <Typography.Paragraph>
          <Typography.Text code copyable={{ text: inviteLink }}>
            {inviteLink}
          </Typography.Text>
        </Typography.Paragraph>
        <Button onClick={() => void copyLink()}>{t('org.invitations.copy')}</Button>
      </Modal>
    </Card>
  );
}
