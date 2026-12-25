// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Card, Descriptions, Popconfirm, Space, Tag, Typography } from 'antd';
import type { AssetView } from '../../api/api';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';

export function AssetConnectionCard(props: {
  asset: AssetView;
  busy: string | null;
  onProbe: () => void | Promise<void>;
  onReset: () => void;
  onEdit: () => void;
  onDelete: () => void;
}) {
  const { asset, busy } = props;
  return (
    <Card
      title={t('assets.section.connection')}
      extra={
        <Space size={8} wrap>
          <Can button="assets.create">
            <Button
              size="small"
              loading={busy === `probe:${asset.id}`}
              onClick={() => void props.onProbe()}
            >
              {t('assets.probe')}
            </Button>
          </Can>
          <Can button="assets.create">
            <Popconfirm
              title={t('assets.resetConfirmTitle')}
              description={t('assets.resetConfirmBody')}
              okText={t('assets.resetOk')}
              cancelText={t('common.rethink')}
              okButtonProps={{ danger: true }}
              onConfirm={() => void props.onReset()}
            >
              <Button
                size="small"
                disabled={asset.hostKeyFingerprint === null}
                loading={busy === `reset:${asset.id}`}
              >
                {t('assets.resetHostKey')}
              </Button>
            </Popconfirm>
          </Can>
          <Can button="assets.create">
            <Button size="small" onClick={props.onEdit}>
              {t('assets.edit')}
            </Button>
          </Can>
          <Can button="assets.create">
            <Popconfirm
              title={t('assets.deleteConfirmTitle')}
              description={t('assets.deleteConfirmBody')}
              okText={t('assets.deleteOk')}
              cancelText={t('common.rethink')}
              okButtonProps={{ danger: true }}
              onConfirm={() => void props.onDelete()}
            >
              <Button size="small" danger loading={busy === `delete:${asset.id}`}>
                {t('assets.deleteOk')}
              </Button>
            </Popconfirm>
          </Can>
        </Space>
      }
    >
      <Descriptions
        column={{ xs: 1, sm: 2 }}
        size="small"
        items={[
          { label: t('assets.name'), children: asset.name },
          {
            label: t('assets.address'),
            children: (
              <Typography.Text code>
                {asset.host}:{asset.port}
              </Typography.Text>
            ),
          },
          { label: t('assets.username'), children: asset.username },
          {
            label: t('assets.authType'),
            children: (
              <Tag variant="filled">
                {t(asset.authType === 'PASSWORD' ? 'assets.auth.password' : 'assets.auth.key')}
              </Tag>
            ),
          },
          {
            label: t('assets.fingerprint'),
            children:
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
          { label: t('assets.remark'), children: asset.remark ?? '—' },
        ]}
      />
    </Card>
  );
}
