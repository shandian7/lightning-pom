// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Form, Input, Modal, Popconfirm, Select, Space, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import { EnumTag } from '../../components/EnumTag';
import { useCallback, useEffect, useMemo, useState, type ReactNode } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  isFailure,
  listMcpClients,
  registerMcpClient,
  revokeMcpClient,
  testMcpClient,
  type Failure,
  type McpClientRegistration,
  type McpClientView,
  type Page,
} from '../../api/api';
import { FailureAlert } from '../../components/FailureAlert';
import { useReport } from '../../components/FailureReporter';
import { ReadableTable } from '../../components/ReadableTable';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';

/** The OWNER-only MCP client registry. The token is shown once, then only its prefix is ever visible. */
export function McpClientsCard() {
  const onReadFailure = useReport('mcp.clients');
  const onWriteFailure = useReport('mcp.clients-write');
  const [page, setPage] = useState<Page<McpClientView> | null>(null);
  const [failure, setFailure] = useState<Failure | null>(null);
  const [pageNo, setPageNo] = useState(1);
  const [busy, setBusy] = useState(false);
  const [open, setOpen] = useState(false);
  const [issued, setIssued] = useState<McpClientRegistration | null>(null);
  const [tested, setTested] = useState<Record<string, ReactNode>>({});
  const [form] = Form.useForm<{ name: string; clientId: string; role: string }>();

  const reload = useCallback(async () => {
    const answer = await listMcpClients(pageNo, DEFAULT_PAGE_SIZE);
    if (isFailure(answer)) {
      setFailure(answer);
      onReadFailure(answer);
      return;
    }
    setFailure(null);
    onReadFailure(null);
    setPage(answer);
  }, [onReadFailure, pageNo]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const register = useCallback(
    async (values: { name: string; clientId: string; role: string }) => {
      setBusy(true);
      const answer = await registerMcpClient(
        values.name.trim(),
        values.clientId.trim(),
        values.role,
      );
      setBusy(false);
      if (isFailure(answer)) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      setOpen(false);
      form.resetFields();
      setIssued(answer);
      void reload();
    },
    [form, onWriteFailure, reload],
  );

  const revoke = useCallback(
    async (row: McpClientView) => {
      setBusy(true);
      const answer = await revokeMcpClient(row.id);
      setBusy(false);
      if (isFailure(answer)) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      void reload();
    },
    [onWriteFailure, reload],
  );

  const test = useCallback(async (row: McpClientView) => {
    const answer = await testMcpClient(row.id);
    if (isFailure(answer)) {
      setTested((current) => ({ ...current, [row.id]: t('mcp.test.failed') }));
      return;
    }
    setTested((current) => ({
      ...current,
      [row.id]: answer.ok ? t('mcp.test.ok') : t('mcp.test.failed'),
    }));
  }, []);

  const columns: TableProps<McpClientView>['columns'] = useMemo(
    () => [
      { title: t('mcp.column.name'), dataIndex: 'name', ellipsis: true },
      { title: t('mcp.column.clientId'), dataIndex: 'clientId', ellipsis: true },
      {
        title: t('mcp.column.role'),
        dataIndex: 'role',
        width: 110,
        render: (role: string) => <EnumTag domain="mcpRole" value={role} />,
      },
      { title: t('mcp.column.tokenPrefix'), dataIndex: 'tokenPrefix', width: 140 },
      {
        title: t('mcp.column.lastUsed'),
        dataIndex: 'lastUsedAt',
        width: 180,
        render: (at: string | null) => (at ? when(at) : '—'),
      },
      {
        title: t('mcp.column.state'),
        dataIndex: 'revokedAt',
        width: 110,
        render: (at: string | null) =>
          at ? (
            <Tag color="red">{t('mcp.state.revoked')}</Tag>
          ) : (
            <Tag color="green">{t('mcp.state.active')}</Tag>
          ),
      },
      {
        title: t('system.column.actions'),
        key: 'actions',
        width: 210,
        render: (_: unknown, row: McpClientView) => (
          <Space size={4}>
            <Button size="small" onClick={() => void test(row)}>
              {t('mcp.action.test')}
            </Button>
            {row.revokedAt ? null : (
              <Popconfirm
                title={t('mcp.revoke.confirm')}
                description={t('mcp.revoke.body')}
                onConfirm={() => void revoke(row)}
              >
                <Button size="small" danger disabled={busy}>
                  {t('mcp.action.revoke')}
                </Button>
              </Popconfirm>
            )}
            {tested[row.id] ? (
              <Typography.Text type="secondary">{tested[row.id]}</Typography.Text>
            ) : null}
          </Space>
        ),
      },
    ],
    [t, when, test, revoke, busy, tested],
  );

  return (
    <Space orientation="vertical" size={8} style={{ width: '100%' }}>
      {failure ? (
        <FailureAlert
          failure={failure}
          onClose={() => setFailure(null)}
          onRetry={() => void reload()}
          closable={false}
        />
      ) : null}
      <Space>
        <Button type="primary" onClick={() => setOpen(true)}>
          {t('mcp.action.register')}
        </Button>
        <Button onClick={() => void reload()}>{t('common.refresh')}</Button>
      </Space>
      <ReadableTable
        tableId="mcp-clients"
        rowKey="id"
        size="small"
        reading={page?.records ?? null}
        unreadText={failure ? t('mcp.clients.failed') : t('mcp.clients.unread')}
        emptyText={t('mcp.clients.empty')}
        columns={columns}
        pagination={{
          current: pageNo,
          pageSize: DEFAULT_PAGE_SIZE,
          total: page?.total ?? 0,
          onChange: setPageNo,
          hideOnSinglePage: true,
        }}
        scroll={{ x: 1080 }}
      />
      <Modal
        title={t('mcp.register.title')}
        open={open}
        onCancel={() => setOpen(false)}
        onOk={() => form.submit()}
        confirmLoading={busy}
        destroyOnHidden
      >
        <Form
          form={form}
          layout="vertical"
          onFinish={register}
          initialValues={{ role: 'OBSERVER' }}
        >
          <Form.Item name="name" label={t('mcp.column.name')} rules={[{ required: true }]}>
            <Input maxLength={128} />
          </Form.Item>
          <Form.Item
            name="clientId"
            label={t('mcp.column.clientId')}
            rules={[
              { required: true },
              { pattern: /^[a-z0-9][a-z0-9-]{0,31}$/, message: t('mcp.register.clientIdRule') },
            ]}
          >
            <Input maxLength={32} placeholder="cursor" />
          </Form.Item>
          <Form.Item name="role" label={t('mcp.column.role')} rules={[{ required: true }]}>
            <Select
              options={[
                { value: 'OBSERVER', label: 'OBSERVER' },
                { value: 'OPERATOR', label: 'OPERATOR' },
                { value: 'OWNER', label: 'OWNER' },
              ]}
            />
          </Form.Item>
        </Form>
      </Modal>
      <Modal
        title={t('mcp.token.title')}
        open={issued !== null}
        onCancel={() => setIssued(null)}
        footer={<Button onClick={() => setIssued(null)}>{t('common.close')}</Button>}
      >
        <Typography.Paragraph type="warning">{t('mcp.token.once')}</Typography.Paragraph>
        <Typography.Paragraph copyable code>
          {issued?.token}
        </Typography.Paragraph>
      </Modal>
    </Space>
  );
}
