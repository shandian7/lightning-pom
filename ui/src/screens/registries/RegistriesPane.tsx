// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { IdentifierText } from '../../components/IdentifierText';
import { ReadableTable } from '../../components/ReadableTable';
import { PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { Button, Form, Input, Popconfirm, Space, Typography } from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  createRegistry,
  deleteRegistry,
  isFailure,
  listRegistries,
  type Page,
  type RegistryView,
} from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { useReport } from '../../components/FailureReporter';
import { when, whenDate } from '../../utils/time';
import { PageBar } from '../../components/PageBar';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import { BarChart } from '../../components/charts/HomeCharts';
import { useReadFailure } from '../../hooks/useReadFailure';

/**
 * The tenant's private registry credentials. OWNER is the only role the routes answer (the backend refuses
 * everyone else), and the secret is write-only by contract: the form collects it, the table never shows it,
 * and a response that did carry one would have nowhere to render.
 */
export function RegistriesPane() {
  const onReadFailure = useReport('docker.registries');
  const onWriteFailure = useReport('docker.registries-write');
  const [rowPage, setRowPage] = useState<Page<RegistryView> | null>(null);
  const [readFailure, setReadFailure] = useReadFailure();
  const rows = rowPage?.records ?? null;
  const [pageNo, setPageNo] = useState(1);
  const [pageSize, setPageSize] = useState(DEFAULT_PAGE_SIZE);
  const [busy, setBusy] = useState(false);
  const [form] = Form.useForm<{ host: string; username: string; secret: string }>();

  const reload = useCallback(async () => {
    const answer = await listRegistries(pageNo, pageSize);
    if (isFailure(answer)) {
      setReadFailure(answer);
      onReadFailure(escalatedFailure([answer]));
      return false;
    }
    setReadFailure(null);
    onReadFailure(null);
    setRowPage(answer);
    return true;
  }, [onReadFailure, pageNo, pageSize, setReadFailure]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const createdRows = useCallback(() => {
    const counts = new Map<string, number>();
    for (const row of rows ?? []) {
      const day = whenDate(row.createdAtEpochMillis);
      counts.set(day, (counts.get(day) ?? 0) + 1);
    }
    return [...counts.entries()]
      .sort((left, right) => left[0].localeCompare(right[0]))
      .map(([name, value]) => ({ name, value }));
  }, [rows]);

  const onCreate = useCallback(
    async (values: { host: string; username: string; secret: string }) => {
      setBusy(true);
      const answer = await createRegistry(
        values.host.trim(),
        values.username.trim(),
        values.secret,
      );
      setBusy(false);
      if (isFailure(answer)) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      form.resetFields();
      void reload();
    },
    [form, onWriteFailure, reload],
  );

  const onDelete = useCallback(
    async (id: string) => {
      setBusy(true);
      const answer = await deleteRegistry(id);
      setBusy(false);
      if (answer !== true) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      void reload();
    },
    [onWriteFailure, reload],
  );

  const columns: TableProps<RegistryView>['columns'] = useMemo(
    () => [
      { title: t('docker.registries.host'), dataIndex: 'host', ellipsis: true },
      { title: t('docker.registries.username'), dataIndex: 'username', ellipsis: true },
      {
        title: t('docker.registries.createdBy'),
        dataIndex: 'createdBy',
        width: 160,
        ellipsis: true,
        render: (value: string, row: RegistryView) => (
          <IdentifierText id={value} label={row.createdByName} />
        ),
      },
      {
        title: t('docker.registries.createdAt'),
        dataIndex: 'createdAtEpochMillis',
        width: 180,
        render: (at: string) => when(at),
      },
      {
        title: t('docker.containers.actions'),
        key: 'actions',
        width: 90,
        render: (_: unknown, row: RegistryView) => (
          <Can button="registries.delete">
            <Popconfirm
              title={t('docker.removeConfirmTitle')}
              description={t('docker.registries.removeConfirmBody')}
              okText={t('docker.confirmOk')}
              cancelText={t('common.rethink')}
              onConfirm={() => void onDelete(row.id)}
            >
              <Button size="small" danger disabled={busy}>
                {t('docker.action.remove')}
              </Button>
            </Popconfirm>
          </Can>
        ),
      },
    ],
    [t, when, onDelete, busy],
  );

  return (
    <Space orientation="vertical" size={12} style={{ width: '100%' }}>
      <Form form={form} layout="inline" onFinish={onCreate}>
        <Form.Item
          name="host"
          rules={[{ required: true, message: t('docker.registries.needHost') }]}
        >
          <Input placeholder={t('docker.registries.host')} style={{ width: 200 }} />
        </Form.Item>
        <Form.Item
          name="username"
          rules={[{ required: true, message: t('docker.registries.needUsername') }]}
        >
          <Input placeholder={t('docker.registries.username')} style={{ width: 160 }} />
        </Form.Item>
        <Form.Item
          name="secret"
          rules={[{ required: true, message: t('docker.registries.needSecret') }]}
        >
          <Input.Password
            placeholder={t('docker.registries.secret')}
            autoComplete="new-password"
            style={{ width: 160 }}
          />
        </Form.Item>
        <Form.Item>
          <Can button="registries.create">
            <Button type="primary" htmlType="submit" icon={<PlusOutlined />} loading={busy}>
              {t('docker.registries.create')}
            </Button>
          </Can>
        </Form.Item>
      </Form>
      <Space size={8}>
        <Button size="small" icon={<ReloadOutlined />} onClick={() => void reload()}>
          {t('common.refresh')}
        </Button>
        <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
          {t('docker.registries.caveat')}
        </Typography.Text>
      </Space>
      <InlineFailures failures={[readFailure]} onRetry={() => void reload()} />
      <BarChart rows={createdRows()} ariaLabel={t('registries.charts.created')} height={200} />
      <ReadableTable
        tableId="registries"
        rowKey="id"
        size="small"
        pagination={false}
        loading={rows === null}
        columns={columns}
        reading={rows ?? null}
        scroll={{ x: 700 }}
        emptyText={t('docker.registries.empty')}
        toolbarExtra={
          <PageBar
            page={rowPage}
            marginTop={0}
            onChange={(current, size) => {
              setPageNo(current);
              setPageSize(size);
            }}
          />
        }
      />
    </Space>
  );
}
