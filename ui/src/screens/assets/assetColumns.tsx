// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Space, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import type { AssetAuthType, AssetView } from '../../api/api';
import { t } from '../../i18n/i18n';
import { scrollToTop } from '../../utils/scroll';

/** Asset roster columns: identity, host, auth kind, pinned host key and the open action. */
export function assetColumns(input: {
  navigate: (next: string, replace?: boolean) => void;
}): TableProps<AssetView>['columns'] {
  const { navigate } = input;
  return [
    { title: t('assets.name'), dataIndex: 'name', key: 'name' },
    {
      title: t('assets.address'),
      key: 'address',
      render: (_: unknown, asset: AssetView) => (
        <Typography.Text code>
          {asset.host}:{asset.port}
        </Typography.Text>
      ),
    },
    { title: t('assets.username'), dataIndex: 'username', key: 'username' },
    {
      title: t('assets.authType'),
      dataIndex: 'authType',
      key: 'authType',
      render: (value: AssetAuthType) => (
        <Tag variant="filled">
          {t(value === 'PASSWORD' ? 'assets.auth.password' : 'assets.auth.key')}
        </Tag>
      ),
    },
    {
      title: t('assets.fingerprint'),
      key: 'fingerprint',
      render: (_: unknown, asset: AssetView) =>
        asset.hostKeyFingerprint === null ? (
          <Tag>{t('assets.fingerprint.unpinned')}</Tag>
        ) : (
          <Space size={4} wrap>
            <Tag color="green">{t('assets.fingerprint.pinned')}</Tag>
            <Typography.Text code copyable={{ text: asset.hostKeyFingerprint }}>
              {asset.hostKeyFingerprint}
            </Typography.Text>
          </Space>
        ),
    },
    {
      title: t('assets.remark'),
      dataIndex: 'remark',
      key: 'remark',
      render: (value: string | null) => value ?? '',
    },
    {
      title: t('common.actions'),
      key: 'open',
      width: 110,
      render: (_: unknown, asset: AssetView) => (
        <Button
          size="small"
          onClick={() => {
            navigate(`${asset.id}/connection`);
            scrollToTop();
          }}
        >
          {t('assets.open')}
        </Button>
      ),
    },
  ];
}
