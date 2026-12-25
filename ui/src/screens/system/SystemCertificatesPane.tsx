// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { PlusOutlined } from '@ant-design/icons';
import { Button, Popconfirm, Space, Tag } from 'antd';
import type { TableProps } from 'antd';
import type { Failure, SystemCertificate } from '../../api/api';
import { FailureAlert } from '../../components/FailureAlert';
import { ReadableTable } from '../../components/ReadableTable';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';

export function SystemCertificatesPane(props: {
  certificates: SystemCertificate[] | null;
  failure: Failure | undefined;
  busy: boolean;
  onDismissFailure: () => void;
  onRetry: () => void;
  onAdd: () => void;
  onRemove: (row: SystemCertificate) => void;
}) {
  const { certificates, failure, busy } = props;
  const columns: TableProps<SystemCertificate>['columns'] = [
    { title: t('system.column.name'), dataIndex: 'name' },
    { title: t('system.column.purpose'), dataIndex: 'purpose' },
    { title: t('system.column.notAfter'), dataIndex: 'notAfter', render: (v: string) => when(v) },
    {
      title: t('system.column.expiry'),
      dataIndex: 'expiry',
      render: (v: string) => (
        <Tag color={v === 'EXPIRED' ? 'red' : v === 'EXPIRING_SOON' ? 'orange' : 'green'}>{v}</Tag>
      ),
    },
    { title: t('system.column.fingerprint'), dataIndex: 'fingerprint', ellipsis: true },
    {
      title: t('system.column.actions'),
      key: 'actions',
      render: (_: unknown, row) => (
        // A deleted TLS or signing certificate can make the service unusable, so the row asks first.
        <Popconfirm
          title={t('system.confirm.deleteCert')}
          okText={t('system.action.delete')}
          cancelText={t('common.rethink')}
          onConfirm={() => props.onRemove(row)}
        >
          <Button size="small" danger disabled={busy}>
            {t('system.action.delete')}
          </Button>
        </Popconfirm>
      ),
    },
  ];

  return (
    <Space orientation="vertical" size={8} style={{ width: '100%' }}>
      {failure ? (
        <FailureAlert
          failure={failure}
          onClose={props.onDismissFailure}
          onRetry={props.onRetry}
          closable={false}
        />
      ) : null}
      <Button type="primary" icon={<PlusOutlined />} onClick={props.onAdd}>
        {t('system.action.addCertificate')}
      </Button>
      <ReadableTable
        tableId="system-certificates"
        rowKey="id"
        size="small"
        reading={certificates}
        unreadText={failure ? t('system.certificates.failed') : t('system.certificates.unread')}
        emptyText={t('system.certificates.empty')}
        columns={columns}
        pagination={{
          pageSize: 10,
          showSizeChanger: true,
          pageSizeOptions: [10, 20, 50, 100],
          hideOnSinglePage: true,
        }}
        scroll={{ x: 910 }}
      />
    </Space>
  );
}
