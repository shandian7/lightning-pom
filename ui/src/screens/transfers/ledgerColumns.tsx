// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Popconfirm, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import { EnumTag } from '../../components/EnumTag';
import { when } from '../../utils/time';
import type { TransferRow } from '../../api/api';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';

const STATE_COLOR: Record<TransferRow['state'], string> = {
  IN_FLIGHT: 'processing',
  COMPLETED: 'success',
  FAILED: 'error',
  CANCELLED: 'default',
};

/**
 * The machine transfer ledger's columns. The cancel action is pinned to the right edge: the table is
 * wider than the console, and an action nobody can see without hunting for a scrollbar is an action
 * that is not there - measured in a 1440 viewport before this was pinned.
 */
export function ledgerColumns(
  onCancel: (transferId: string) => void,
): TableProps<TransferRow>['columns'] {
  return [
    {
      title: t('ledger.direction'),
      dataIndex: 'direction',
      key: 'direction',
      width: 80,
      render: (value: TransferRow['direction']) => (
        <Tag>{value === 'PUSH' ? t('ledger.push') : t('ledger.pull')}</Tag>
      ),
    },
    {
      title: t('common.status'),
      dataIndex: 'state',
      key: 'state',
      width: 110,
      render: (value: TransferRow['state']) => (
        <EnumTag domain="transferState" value={value} color={STATE_COLOR[value]} />
      ),
    },
    {
      title: t('common.bytes'),
      key: 'bytes',
      width: 150,
      render: (_: unknown, row: TransferRow) => `${row.bytesTransferred} / ${row.sizeBytes}`,
    },
    {
      title: t('common.digest'),
      dataIndex: 'sha256',
      key: 'sha256',
      width: 130,
      render: (value: string) => (
        <Typography.Text code ellipsis>
          {value}
        </Typography.Text>
      ),
    },
    {
      title: t('ledger.openedAt'),
      dataIndex: 'openedAtEpochMillis',
      key: 'openedAt',
      width: 170,
      render: when,
    },
    {
      title: t('ledger.progressAt'),
      dataIndex: 'progressAtEpochMillis',
      key: 'progressAt',
      width: 170,
      // progressAt, not updatedAt: a filed cancel touches the row and would make an abandoned transfer look fresh.
      render: when,
    },
    {
      title: t('common.detail'),
      dataIndex: 'detail',
      key: 'detail',
      render: (value: string) =>
        value.length > 0 ? <Typography.Text ellipsis>{value}</Typography.Text> : '—',
    },
    {
      title: t('common.actions'),
      key: 'cancel',
      width: 90,
      fixed: 'right',
      render: (_: unknown, row: TransferRow) => (
        // The gate wraps the popconfirm, not the other way round: a popconfirm attaches its trigger
        // handlers to its child, and a fragment gate in between swallows them.
        <Can button="transfers.cancel">
          <Popconfirm
            title={t('ledger.cancelConfirmTitle')}
            description={t('ledger.cancelConfirmBody')}
            okText={t('ledger.cancelOk')}
            cancelText={t('common.rethink')}
            onConfirm={() => onCancel(row.transferId)}
          >
            <Button size="small" danger disabled={row.state !== 'IN_FLIGHT'}>
              {t('common.cancel')}
            </Button>
          </Popconfirm>
        </Can>
      ),
    },
  ];
}
