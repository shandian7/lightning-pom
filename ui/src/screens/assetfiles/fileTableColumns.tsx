// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { DownloadOutlined } from '@ant-design/icons';
import { Button, Popconfirm, Space, Tag, Tooltip, Typography } from 'antd';
import type { TableProps } from 'antd';
import type { AssetFileEntry, AssetFileType } from '../../api/api';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';
import { isArchive, join, typeKey } from './paths';

/** Column definitions for the asset directory table, kept out of the table container. */
export function fileTableColumns(input: {
  directory: string;
  canWrite: boolean;
  busy: string | null;
  onEnter: (path: string) => void;
  onOpenText: (entry: AssetFileEntry) => void;
  onDownload: (entry: AssetFileEntry) => void;
  onExtract: (entry: AssetFileEntry) => void;
  onRename: (entry: AssetFileEntry) => void;
  onChmod: (entry: AssetFileEntry) => void;
  onRemove: (entry: AssetFileEntry) => void;
  onDeleteDirectory: (entry: AssetFileEntry) => void;
}): TableProps<AssetFileEntry>['columns'] {
  const {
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
    onDeleteDirectory,
  } = input;
  return [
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
                onClick={() => onDeleteDirectory(entry)}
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
  ];
}
