// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import {
  ArrowLeftOutlined,
  FolderAddOutlined,
  ReloadOutlined,
  UploadOutlined,
} from '@ant-design/icons';
import { Alert, Breadcrumb, Button, Card, Checkbox, Space, Typography, Upload } from 'antd';
import type { AssetView } from '../api/api';
import { InlineFailures } from '../components/InlineFailures';
import { t } from '../i18n/i18n';
import { AssetFilesDialogs } from './assetfiles/AssetFilesDialogs';
import { FileTable } from './assetfiles/FileTable';
import { crumbs } from './assetfiles/paths';
import { useAssetFiles } from './assetfiles/useAssetFiles';

/**
 * One SSH asset's filesystem. The read half came first; the write half adds an editor whose save
 * carries the digest it read (so a body somebody else changed is refused, not overwritten), upload with an
 * explicit overwrite choice, a directory creator, and rename/delete on each row.
 *
 * <p>The screen is an internal view of the asset screen rather than a ninth menu: the operator arrives from
 * the row they already chose. A directory is entered, a text file opens in a drawer, and a link is never
 * followed by any button - the control plane refuses that, so a button offering it would always fail.
 *
 * <p>The table, the editor drawer and the three entry dialogs live in {@code assetfiles/};
 * this file owns the listing, the actions it keeps (download, upload, delete) and the notices they earn.
 */
export function AssetFilesScreen(props: {
  asset: AssetView;
  /**
   * The roster's way back. Omitted on the asset page's 文件 tab, where the tab bar is the way back and a
   * second back button would only compete with it.
   */
  onBack?: () => void;
}) {
  const { asset, onBack } = props;
  const files = useAssetFiles(asset);
  const {
    canWrite,
    listing,
    readFailures,
    loading,
    notice,
    busy,
    replaceExisting,
    selected,
    paging,
    directory,
    load,
    navigate,
  } = files;

  return (
    <Card
      title={
        <Space size={8}>
          {onBack === undefined ? null : (
            <Button type="text" size="small" icon={<ArrowLeftOutlined />} onClick={onBack}>
              {t('assets.files.back')}
            </Button>
          )}
          <span>{asset.name}</span>
          <Typography.Text type="secondary">
            {asset.username}@{asset.host}:{asset.port}
          </Typography.Text>
        </Space>
      }
      extra={
        <Space>
          {canWrite ? (
            <Button
              size="small"
              icon={<FolderAddOutlined />}
              onClick={() => files.setOverlay({ kind: 'newDir' })}
            >
              {t('assets.files.newDir')}
            </Button>
          ) : null}
          {canWrite ? (
            <Button
              size="small"
              disabled={selected.length === 0}
              onClick={() => files.setOverlay({ kind: 'compress' })}
            >
              {t('assets.files.compress')}
            </Button>
          ) : null}
          {canWrite ? (
            <Upload
              beforeUpload={(file) => {
                void files.upload(file);
                return false;
              }}
              showUploadList={false}
            >
              <Button size="small" icon={<UploadOutlined />} loading={busy === 'upload'}>
                {t('assets.files.upload')}
              </Button>
            </Upload>
          ) : null}
          {canWrite ? (
            <Checkbox
              checked={replaceExisting}
              onChange={(event) => files.setReplaceExisting(event.target.checked)}
            >
              {t('assets.files.uploadReplace')}
            </Checkbox>
          ) : null}
          <Button
            size="small"
            icon={<ReloadOutlined />}
            loading={loading}
            onClick={() => void load(directory)}
          >
            {t('common.refresh')}
          </Button>
        </Space>
      }
    >
      <Typography.Paragraph type="secondary">{t('assets.files.explainer')}</Typography.Paragraph>
      {notice !== null ? (
        <Alert
          type="success"
          showIcon
          closable
          title={notice}
          style={{ marginBottom: 'var(--lp-space-3)' }}
          onClose={() => files.setNotice(null)}
        />
      ) : null}
      <Breadcrumb
        style={{ marginBottom: 'var(--lp-space-3)' }}
        items={crumbs(directory).map((crumb) => ({
          title: (
            <Button
              type="link"
              size="small"
              style={{ padding: 'var(--lp-space-0)' }}
              onClick={() => navigate(crumb.path)}
            >
              {crumb.label}
            </Button>
          ),
        }))}
      />
      <InlineFailures failures={[readFailures.listing]} onRetry={() => void load(directory)} />
      <FileTable
        listing={listing}
        loading={loading}
        busy={busy}
        canWrite={canWrite}
        selected={selected}
        page={paging.current}
        pageSize={paging.pageSize}
        onSelected={files.setSelected}
        onPageChange={(current, pageSize) => files.setPaging({ current, pageSize })}
        onEnter={navigate}
        onOpenText={files.openText}
        onDownload={(entry) => void files.download(entry)}
        onExtract={(entry) => files.setOverlay({ kind: 'extract', entry })}
        onRename={(entry) => files.setOverlay({ kind: 'rename', entry })}
        onChmod={(entry) => files.setOverlay({ kind: 'chmod', entry })}
        onRemove={(entry) => void files.remove(entry)}
      />

      <AssetFilesDialogs assetId={asset.id} files={files} />
    </Card>
  );
}
