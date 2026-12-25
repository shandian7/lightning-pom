// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { PlusOutlined } from '@ant-design/icons';
import { Button, Popconfirm, Space, Tag } from 'antd';
import type { TableProps } from 'antd';
import type { Failure, SystemBackup } from '../../api/api';
import { EnumTag } from '../../components/EnumTag';
import { FailureAlert } from '../../components/FailureAlert';
import { ReadableTable } from '../../components/ReadableTable';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';

export function SystemBackupsPane(props: {
  backups: SystemBackup[] | null;
  failure: Failure | undefined;
  busy: boolean;
  onDismissFailure: () => void;
  onRetry: () => void;
  onCreate: () => void;
  onRestore: (row: SystemBackup) => void;
  onDelete: (row: SystemBackup) => void;
}) {
  const { backups, failure, busy } = props;
  const columns: TableProps<SystemBackup>['columns'] = [
    {
      title: t('system.column.createdAt'),
      dataIndex: 'createdAtEpochMillis',
      render: (v: string) => when(v),
    },
    { title: t('system.column.size'), dataIndex: 'sizeBytes', render: (v: number) => `${v} B` },
    { title: t('system.column.sha'), dataIndex: 'sha256', ellipsis: true },
    {
      title: t('system.column.offsite'),
      dataIndex: 'offsite',
      render: (value: boolean) => (value ? <Tag color="blue">{t('system.backup.s3')}</Tag> : '—'),
    },
    {
      title: t('system.column.status'),
      dataIndex: 'status',
      render: (v: string) => (
        <EnumTag
          domain="systemComponentStatus"
          value={v}
          color={v === 'READY' ? 'green' : 'orange'}
        />
      ),
    },
    {
      title: t('system.column.actions'),
      key: 'actions',
      render: (_: unknown, row) => (
        <Space>
          {/* Restoring overwrites the live data and needs a restart; deleting a backup is unrecoverable. Both
              ask before they act. */}
          <Popconfirm
            title={t('system.confirm.restore')}
            okText={t('system.action.restore')}
            cancelText={t('common.rethink')}
            onConfirm={() => props.onRestore(row)}
          >
            <Button size="small" disabled={busy || row.status !== 'READY'}>
              {t('system.action.restore')}
            </Button>
          </Popconfirm>
          <Popconfirm
            title={t('system.confirm.deleteBackup')}
            okText={t('system.action.delete')}
            cancelText={t('common.rethink')}
            onConfirm={() => props.onDelete(row)}
          >
            <Button size="small" danger disabled={busy}>
              {t('system.action.delete')}
            </Button>
          </Popconfirm>
        </Space>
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
      <Button type="primary" icon={<PlusOutlined />} disabled={busy} onClick={props.onCreate}>
        {t('system.action.backup')}
      </Button>
      <ReadableTable
        tableId="system-backups"
        rowKey="id"
        size="small"
        reading={backups}
        unreadText={failure ? t('system.backups.failed') : t('system.backups.unread')}
        emptyText={t('system.backups.empty')}
        columns={columns}
        pagination={{
          pageSize: 10,
          showSizeChanger: true,
          pageSizeOptions: [10, 20, 50, 100],
          hideOnSinglePage: true,
        }}
        scroll={{ x: 830 }}
      />
    </Space>
  );
}
