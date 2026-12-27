// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ReloadOutlined } from '@ant-design/icons';
import { Button, Card, Empty, Select, Space } from 'antd';
import type { Agent } from '../../api/api';
import { ReadableTable } from '../../components/ReadableTable';
import { TruncationNotice } from '../../components/TruncationNotice';
import { InlineFailures } from '../../components/InlineFailures';
import { t } from '../../i18n/i18n';
import { FilePreviewModal } from './FilePreviewModal';
import { fileBrowserColumns } from './fileBrowserColumns';
import { useFileBrowser } from './useFileBrowser';

/** The machine panel's read-only file browser: roots, one directory, a bounded text preview. */
export function FileBrowserCard(props: { agent: Agent }) {
  const files = useFileBrowser(props.agent);
  const {
    readFailures,
    roots,
    rootId,
    path,
    entries,
    truncated,
    loading,
    preview,
    openingPath,
    downloadingPath,
    paging,
    segments,
    loadRoots,
    loadPath,
    openText,
    open,
    download,
  } = files;

  const columns = fileBrowserColumns({
    openingPath,
    downloadingPath,
    onOpen: open,
    onDownload: download,
  });

  return (
    <Card
      title={t('files.title')}
      extra={
        <Space size={8} wrap>
          <Select
            size="small"
            aria-label={t('files.root')}
            style={{ minWidth: 140 }}
            value={rootId ?? undefined}
            placeholder={t('files.root')}
            options={roots.map((root) => ({ value: root.name, label: root.name }))}
            onChange={(value) => files.setRootId(value ?? null)}
          />
          <Button
            size="small"
            icon={<ReloadOutlined />}
            loading={loading}
            onClick={() => rootId !== null && void loadPath(rootId, path)}
          >
            {t('common.refresh')}
          </Button>
        </Space>
      }
    >
      <InlineFailures
        failures={[readFailures.listing, readFailures.preview]}
        onRetry={() => {
          void loadRoots();
          if (rootId !== null) {
            void loadPath(rootId, path);
          }
          const entry = files.previewTarget.current;
          if (entry !== null && readFailures.preview !== undefined) {
            void openText(entry);
          }
        }}
      />
      <Space size={4} wrap style={{ marginBottom: 'var(--lp-space-2)' }}>
        <Button
          size="small"
          type="link"
          onClick={() => rootId !== null && void loadPath(rootId, '')}
        >
          {rootId ?? t('files.root')}
        </Button>
        {segments.map((segment, index) => (
          <Button
            key={segments.slice(0, index + 1).join('/')}
            size="small"
            type="link"
            onClick={() =>
              rootId !== null && void loadPath(rootId, segments.slice(0, index + 1).join('/'))
            }
          >
            {segment}
          </Button>
        ))}
      </Space>
      <TruncationNotice truncated={truncated} message={t('files.listTruncated')} />
      <ReadableTable
        tableId="agent-files"
        rowKey="path"
        size="small"
        // A directory reads back whole, up to the protocol's listing window; paging locally keeps that
        // worst case from becoming a thousand DOM rows under one another.
        pagination={{
          current: paging.current,
          pageSize: paging.pageSize,
          onChange: (current, pageSize) => files.setPaging({ current, pageSize }),
          showSizeChanger: true,
          pageSizeOptions: [10, 20, 50, 100],
          hideOnSinglePage: true,
        }}
        loading={loading}
        columns={columns}
        reading={entries}
        emptyText={<Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('files.empty')} />}
        scroll={{ x: 580 }}
      />
      <FilePreviewModal
        preview={preview}
        onClose={() => files.setPreview(null)}
        onDownload={(entry) => void download(entry)}
      />
    </Card>
  );
}
