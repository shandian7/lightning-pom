// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Popconfirm, Space, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import type { TenantVariableView } from '../../api/api';
import { IdentifierText } from '../../components/IdentifierText';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';

/** Columns for the tenant variable list; the card owns reads and deletes. */
export function tenantVariableColumns(input: {
  busy: string | null;
  onDelete: (row: TenantVariableView) => void;
}): TableProps<TenantVariableView>['columns'] {
  const { busy, onDelete } = input;
  return [
    { title: t('variables.key'), dataIndex: 'key', key: 'key', width: 220 },
    {
      title: t('variables.secret'),
      dataIndex: 'secret',
      key: 'secret',
      width: 120,
      render: (value: boolean) => (
        <Tag {...(value ? { color: 'gold' as const } : {})}>
          {t(value ? 'variables.sealed' : 'variables.plain')}
        </Tag>
      ),
    },
    {
      title: t('variables.updatedAt'),
      dataIndex: 'updatedAtEpochMillis',
      key: 'updatedAt',
      width: 180,
      render: when,
    },
    {
      title: t('variables.updatedBy'),
      dataIndex: 'updatedBy',
      key: 'updatedBy',
      width: 180,
      render: (value: string, row: TenantVariableView) => (
        <IdentifierText id={value} label={row.updatedByName} />
      ),
    },
    {
      title: t('common.actions'),
      key: 'actions',
      width: 100,
      render: (_: unknown, row: TenantVariableView) => (
        <Popconfirm
          title={t('variables.deleteConfirmTitle')}
          description={
            <Space orientation="vertical" size={4}>
              <span>{t('variables.deleteConfirmBody', { key: row.key })}</span>
              {row.secret ? (
                <Typography.Text type="secondary">
                  {t('variables.deleteSealedNote')}
                </Typography.Text>
              ) : null}
            </Space>
          }
          okText={t('variables.deleteOk')}
          cancelText={t('common.rethink')}
          onConfirm={() => void onDelete(row)}
        >
          <Button size="small" danger loading={busy === `delete:${row.key}`}>
            {t('common.delete')}
          </Button>
        </Popconfirm>
      ),
    },
  ];
}
