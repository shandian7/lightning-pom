// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ArrowLeftOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Flex, Space, Spin, Tag, Typography } from 'antd';
import type { AssetView } from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { t } from '../../i18n/i18n';
import { usePermissions } from '../../permissions/PermissionProvider';
import { AssetDrawer } from './AssetDrawer';
import { AssetDetailTabs } from './AssetDetailTabs';
import type { AssetSection } from './assetDetailModel';
import { useAssetDetail } from './useAssetDetail';

export { ASSET_SECTIONS, assetSectionOf } from './assetDetailModel';
export type { AssetSection } from './assetDetailModel';

/**
 * One SSH asset as its own page. The roster used to carry the probe, the host-key reset, the edit and the
 * delete as row buttons, and the terminal and the file manager as overlays and a full-page branch; the tab
 * bar is the split between what the connection is and the two things an operator does through it. The
 * section is a hash segment (`#/assets/<id>/files`), so a hand-over link opens the same tab.
 */
export function AssetDetail(props: {
  assetId: string;
  initialAsset: AssetView | null;
  section: AssetSection;
  onSection: (next: AssetSection) => void;
  onBack: () => void;
  onListChanged: () => void;
}) {
  const permissions = usePermissions();
  const detail = useAssetDetail({
    assetId: props.assetId,
    initialAsset: props.initialAsset,
    onBack: props.onBack,
    onListChanged: props.onListChanged,
  });
  const { asset, loading, readFailures, busy, notice, editing } = detail;

  return (
    <>
      <div className="lp-detail-head">
        <Button
          type="text"
          className="lp-detail-back"
          icon={<ArrowLeftOutlined />}
          onClick={props.onBack}
        >
          {t('assets.detail.back')}
        </Button>
        {asset !== null ? (
          <Flex vertical gap={4}>
            <Typography.Title level={2} className="lp-detail-title">
              {asset.name}
            </Typography.Title>
            <Space size={10} wrap className="lp-detail-meta">
              <Typography.Text code>
                {asset.username}@{asset.host}:{asset.port}
              </Typography.Text>
              {asset.hostKeyFingerprint === null ? (
                <Tag>{t('assets.fingerprint.unpinned')}</Tag>
              ) : (
                <Tag color="green">{t('assets.fingerprint.pinned')}</Tag>
              )}
            </Space>
          </Flex>
        ) : null}
      </div>

      <InlineFailures failures={[readFailures.asset]} onRetry={detail.retryRead} />

      {loading ? (
        <Card>
          <Spin description={t('assets.loading')} />
        </Card>
      ) : asset === null ? (
        <Card>
          <Typography.Text type="secondary">{t('assets.detail.unread')}</Typography.Text>
        </Card>
      ) : (
        <>
          {notice !== null ? (
            <Alert
              type="success"
              showIcon
              closable
              title={notice}
              onClose={() => detail.setNotice(null)}
            />
          ) : null}
          <AssetDetailTabs
            asset={asset}
            section={props.section}
            busy={busy}
            canTerminal={permissions.canButton('assets.terminal')}
            canFiles={permissions.canButton('assets.files')}
            canCreate={permissions.canButton('assets.create')}
            onSection={props.onSection}
            onProbe={detail.onProbe}
            onReset={() => void detail.onReset()}
            onEdit={() => detail.setEditing(true)}
            onDelete={() => void detail.onDelete()}
          />
        </>
      )}

      <AssetDrawer
        editing={editing ? asset : null}
        busy={busy}
        onClose={() => detail.setEditing(false)}
        onSave={(values) => void detail.onSave(values)}
      />
    </>
  );
}
