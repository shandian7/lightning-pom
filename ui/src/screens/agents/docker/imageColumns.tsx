// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Popconfirm, Space, Typography } from 'antd';
import type { TableProps } from 'antd';
import type { ImageView } from '../../../api/api';
import { Can } from '../../../permissions/PermissionProvider';
import { t } from '../../../i18n/i18n';
import { whenDate } from '../../../utils/time';

/** Megabyte-scale sizes read better as units than as thirteen digits; the engine reports bytes. */
export function humanSize(bytes: number): string {
  if (bytes >= 1024 * 1024 * 1024) {
    return `${(bytes / (1024 * 1024 * 1024)).toFixed(1)} GB`;
  }
  if (bytes >= 1024 * 1024) {
    return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  }
  if (bytes >= 1024) {
    return `${(bytes / 1024).toFixed(1)} KB`;
  }
  return `${bytes} B`;
}

/** Image table columns: tags, size, creation time and the guarded remove action. */
export function imageColumns(input: {
  busy: boolean;
  onRemove: (image: string) => void;
}): TableProps<ImageView>['columns'] {
  const { busy, onRemove } = input;
  return [
    {
      title: t('docker.images.tags'),
      dataIndex: 'repoTags',
      ellipsis: true,
      render: (tags: string[], row: ImageView) => (
        <Space size={4}>
          <Typography.Text strong>{tags[0] ?? `<${row.id.slice(0, 12)}>`}</Typography.Text>
          {tags.length > 1 ? (
            <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
              +{tags.length - 1}
            </Typography.Text>
          ) : null}
        </Space>
      ),
    },
    {
      title: t('docker.images.size'),
      dataIndex: 'sizeBytes',
      width: 110,
      render: (bytes: number) => humanSize(bytes),
    },
    {
      title: t('docker.images.created'),
      dataIndex: 'createdEpochSeconds',
      width: 130,
      render: (seconds: number) => whenDate(seconds * 1000),
    },
    {
      title: t('docker.containers.actions'),
      key: 'actions',
      width: 100,
      render: (_: unknown, row: ImageView) => {
        const name = row.repoTags[0] ?? row.id;
        return (
          <Can action="MANAGE_DOCKER">
            <Popconfirm
              title={t('docker.removeConfirmTitle')}
              description={t('docker.images.removeConfirmBody')}
              okText={t('docker.confirmOk')}
              cancelText={t('common.rethink')}
              okButtonProps={{ danger: true }}
              onConfirm={() => void onRemove(name)}
            >
              <Button size="small" danger disabled={busy}>
                {t('docker.action.remove')}
              </Button>
            </Popconfirm>
          </Can>
        );
      },
    },
  ];
}
