// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Input, Modal, Typography } from 'antd';
import { useMemo, useState } from 'react';
import type { AssetFileEntry, AssetListing } from '../../api/api';
import { ReadableTable } from '../../components/ReadableTable';
import { t } from '../../i18n/i18n';
import { fileTableColumns } from './fileTableColumns';

/**
 * The directory table: presentational, so the screen owns the reads and the writes and
 * this file owns only how a row is drawn and which button calls which callback.
 */
export function FileTable(props: {
  listing: AssetListing | null;
  loading: boolean;
  busy: string | null;
  /** MANAGE_FILES: the row's write actions disappear for a reader who may only browse and download. */
  canWrite: boolean;
  selected: string[];
  page: number;
  pageSize: number;
  onSelected: (names: string[]) => void;
  onPageChange: (page: number, pageSize: number) => void;
  onEnter: (path: string) => void;
  onOpenText: (entry: AssetFileEntry) => void;
  onDownload: (entry: AssetFileEntry) => void;
  onExtract: (entry: AssetFileEntry) => void;
  onRename: (entry: AssetFileEntry) => void;
  onChmod: (entry: AssetFileEntry) => void;
  onRemove: (entry: AssetFileEntry) => void;
}) {
  const {
    listing,
    loading,
    busy,
    canWrite,
    selected,
    page,
    pageSize,
    onSelected,
    onPageChange,
    onEnter,
    onOpenText,
    onDownload,
    onExtract,
    onRename,
    onChmod,
    onRemove,
  } = props;
  const directory = listing?.path ?? '/';
  // A recursive delete is the one action on this table whose blast radius is not visible from the row, so it
  // gets the console's name-echo confirmation (the same pattern the service screens use) instead of the file
  // case's one-click Popconfirm.
  const [deletingDir, setDeletingDir] = useState<AssetFileEntry | null>(null);
  const [typedName, setTypedName] = useState('');

  const columns = useMemo(
    () =>
      fileTableColumns({
        directory,
        canWrite,
        busy,
        onEnter,
        onOpenText,
        onDownload,
        onExtract,
        onRename,
        onChmod,
        onRemove,
        onDeleteDirectory: (entry) => {
          setTypedName('');
          setDeletingDir(entry);
        },
      }),
    [
      directory,
      canWrite,
      busy,
      onEnter,
      onOpenText,
      onDownload,
      onExtract,
      onRename,
      onChmod,
      onRemove,
    ],
  );

  return (
    <>
      <ReadableTable
        tableId="asset-files"
        rowKey="name"
        size="small"
        // Controlled: a directory's entries are read whole, so a page number left over from the previous
        // directory would survive the swap and come back when a larger directory returns. The screen owns
        // the page and resets it on navigation; this table only reports what the operator picked.
        // The page length is a DOM window, not the project's list default: this is one whole directory read
        // back and cut here, and a directory may hold ten thousand names - ten rows to a page would mean a
        // thousand pages to walk. The asset listing refuses a directory over its cap rather than cutting it,
        // so a short list here means the directory itself is short.
        pagination={{
          current: page,
          pageSize,
          onChange: onPageChange,
          showSizeChanger: true,
          pageSizeOptions: ['100', '200', '500'],
        }}
        loading={loading}
        columns={columns}
        reading={listing?.entries ?? null}
        scroll={{ x: 1180 }}
        rowSelection={
          canWrite
            ? {
                selectedRowKeys: selected,
                onChange: (keys) => onSelected(keys.map(String)),
                getCheckboxProps: (entry) => ({
                  disabled: entry.type === 'LINK' || entry.type === 'OTHER',
                }),
              }
            : undefined
        }
        unreadText={t('assets.files.unread')}
        emptyText={t('assets.files.empty')}
      />
      <Modal
        open={deletingDir !== null}
        title={t('assets.files.deleteDirTitle', { name: deletingDir?.name ?? '' })}
        okText={t('assets.files.delete')}
        cancelText={t('common.rethink')}
        okButtonProps={{
          danger: true,
          disabled: deletingDir === null || typedName.trim() !== deletingDir.name,
        }}
        onOk={() => {
          const entry = deletingDir;
          setDeletingDir(null);
          setTypedName('');
          if (entry !== null) {
            onRemove(entry);
          }
        }}
        onCancel={() => {
          setDeletingDir(null);
          setTypedName('');
        }}
      >
        <Typography.Paragraph type="secondary">
          {t('assets.files.deleteDirBody')}
        </Typography.Paragraph>
        <Input
          value={typedName}
          placeholder={t('assets.files.deleteDirTypeName')}
          aria-label={t('assets.files.deleteDirTypeName')}
          onChange={(event) => setTypedName(event.target.value)}
        />
      </Modal>
    </>
  );
}
