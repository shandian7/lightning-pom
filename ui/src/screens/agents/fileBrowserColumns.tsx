// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button } from 'antd';
import type { TableProps } from 'antd';
import type { FileEntry } from '../../api/api';
import { t } from '../../i18n/i18n';
import { humanSize, when } from './fileBrowserModel';

export function fileBrowserColumns(params: {
  openingPath: string | null;
  downloadingPath: string | null;
  onOpen: (entry: FileEntry) => void | Promise<void>;
  onDownload: (entry: FileEntry) => void | Promise<void>;
}): TableProps<FileEntry>['columns'] {
  const { openingPath, downloadingPath, onOpen, onDownload } = params;
  return [
    {
      title: t('files.name'),
      key: 'name',
      render: (_, entry) => (
        <Button
          type="link"
          size="small"
          loading={openingPath === entry.path}
          onClick={() => void onOpen(entry)}
        >
          {entry.directory ? `${entry.name}/` : entry.name}
        </Button>
      ),
    },
    {
      title: t('files.size'),
      key: 'size',
      width: 120,
      render: (_, entry) => (entry.directory ? '—' : humanSize(entry.sizeBytes)),
    },
    {
      title: t('files.modified'),
      key: 'modified',
      width: 190,
      render: (_, entry) => when(entry.modifiedAtEpochMillis),
    },
    {
      title: t('common.actions'),
      key: 'download',
      width: 90,
      render: (_, entry) =>
        entry.directory ? null : (
          <Button
            size="small"
            loading={downloadingPath === entry.path}
            disabled={downloadingPath !== null && downloadingPath !== entry.path}
            onClick={() => void onDownload(entry)}
          >
            {t('files.download')}
          </Button>
        ),
    },
  ];
}
