import { DownloadOutlined } from '@ant-design/icons';
import { Button, Input, Modal, Popconfirm, Space, Tag, Tooltip, Typography } from 'antd';
import type { TableProps } from 'antd';
import { useMemo, useState } from 'react';
import type { AssetFileEntry, AssetFileType, AssetListing } from '../../api/api';
import { ReadableTable } from '../../components/ReadableTable';
import { when } from '../../utils/time';
import { t } from '../../i18n/i18n';
import { join, isArchive, typeKey } from './paths';

/**
 * The directory table (M2, 2026-11-12): presentational, so the screen owns the reads and the writes and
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

  const columns: TableProps<AssetFileEntry>['columns'] = useMemo(
    () => [
      {
        title: t('assets.files.name'),
        key: 'name',
        render: (_: unknown, entry: AssetFileEntry) =>
          entry.type === 'DIR' ? (
            <Button
              type="link"
              size="small"
              style={{ padding: 'var(--lp-space-0)' }}
              onClick={() => onEnter(join(directory, entry.name))}
            >
              {entry.name}/
            </Button>
          ) : (
            <Space size={6}>
              <span>{entry.name}</span>
              {entry.type === 'LINK' ? (
                <Typography.Text type="secondary">→ {entry.link ?? '?'}</Typography.Text>
              ) : null}
            </Space>
          ),
      },
      {
        title: t('assets.files.type'),
        dataIndex: 'type',
        key: 'type',
        width: 90,
        render: (type: AssetFileType) => <Tag variant="filled">{t(typeKey(type))}</Tag>,
      },
      {
        title: t('assets.files.size'),
        dataIndex: 'size',
        key: 'size',
        width: 110,
        render: (size: number, entry: AssetFileEntry) =>
          entry.type === 'DIR' ? '—' : size.toLocaleString(),
      },
      {
        title: t('assets.files.mtime'),
        dataIndex: 'mtimeEpochMillis',
        key: 'mtime',
        width: 190,
        render: (value: string | null) => when(value),
      },
      {
        title: t('assets.files.mode'),
        dataIndex: 'mode',
        key: 'mode',
        width: 90,
        render: (value: string | null) =>
          value === null ? '—' : <Typography.Text code>{value}</Typography.Text>,
      },
      {
        title: t('assets.files.owner'),
        key: 'owner',
        width: 150,
        render: (_: unknown, entry: AssetFileEntry) =>
          entry.owner === null && entry.group === null
            ? '—'
            : `${entry.owner ?? '—'} / ${entry.group ?? '—'}`,
      },
      {
        title: t('common.actions'),
        key: 'actions',
        width: 390,
        render: (_: unknown, entry: AssetFileEntry) => {
          const path = join(directory, entry.name);
          return (
            <Space size={4} wrap>
              {entry.type === 'FILE' ? (
                entry.editable ? (
                  <Button
                    size="small"
                    loading={busy === `text:${path}`}
                    onClick={() => onOpenText(entry)}
                  >
                    {t('assets.files.view')}
                  </Button>
                ) : (
                  <Tooltip title={t('assets.files.tooLarge')}>
                    <span>
                      <Button size="small" disabled>
                        {t('assets.files.view')}
                      </Button>
                    </span>
                  </Tooltip>
                )
              ) : null}
              {entry.type === 'FILE' ? (
                <Button
                  size="small"
                  icon={<DownloadOutlined />}
                  loading={busy === `download:${path}`}
                  onClick={() => onDownload(entry)}
                >
                  {t('assets.files.download')}
                </Button>
              ) : null}
              {entry.type === 'FILE' && isArchive(entry.name) && canWrite ? (
                <Button size="small" onClick={() => onExtract(entry)}>
                  {t('assets.files.extract')}
                </Button>
              ) : null}
              {canWrite ? (
                <Button size="small" onClick={() => onRename(entry)}>
                  {t('assets.files.rename')}
                </Button>
              ) : null}
              {canWrite && entry.type !== 'LINK' ? (
                <Button size="small" onClick={() => onChmod(entry)}>
                  {t('assets.files.chmod')}
                </Button>
              ) : null}
              {canWrite && entry.type === 'DIR' ? (
                <Button
                  size="small"
                  danger
                  loading={busy === `delete:${entry.name}`}
                  onClick={() => {
                    setTypedName('');
                    setDeletingDir(entry);
                  }}
                >
                  {t('assets.files.delete')}
                </Button>
              ) : null}
              {canWrite && entry.type !== 'DIR' ? (
                <Popconfirm
                  title={t('assets.files.deleteTitle', { name: entry.name })}
                  description={t('assets.files.deleteBody')}
                  okText={t('assets.files.delete')}
                  cancelText={t('common.rethink')}
                  okButtonProps={{ danger: true }}
                  onConfirm={() => onRemove(entry)}
                >
                  <Button size="small" danger loading={busy === `delete:${entry.name}`}>
                    {t('assets.files.delete')}
                  </Button>
                </Popconfirm>
              ) : null}
            </Space>
          );
        },
      },
    ],
    [
      t,
      canWrite,
      onEnter,
      directory,
      join,
      typeKey,
      when,
      busy,
      onOpenText,
      onDownload,
      isArchive,
      onExtract,
      onRename,
      onChmod,
      setTypedName,
      setDeletingDir,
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
