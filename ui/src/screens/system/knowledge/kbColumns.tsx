// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Popconfirm, Space, Tag, Tooltip, Typography } from 'antd';
import type { TableProps } from 'antd';
import { useMemo } from 'react';
import {
  isFailure,
  type Failure,
  type KbDatasetView,
  type KbDocumentView,
  type KbSearchView,
} from '../../../api/api';
import { t } from '../../../i18n/i18n';
import { when } from '../../../utils/time';
import { DEFAULT_DATASET_ID, MODES, type MergedHit, type Mode } from './model';

/** Column definitions for the knowledge workspace tables (documents, datasets and bench results). */
export function useKbColumns(args: {
  canManage: boolean;
  openChunks: (row: KbDocumentView) => Promise<void>;
  removeDocument: (id: string) => Promise<void>;
  openDatasetModal: (row?: KbDatasetView) => void;
  archiveDataset: (row: KbDatasetView) => Promise<void>;
  results: Partial<Record<Mode, KbSearchView | Failure>>;
}) {
  const { canManage, openChunks, removeDocument, openDatasetModal, archiveDataset, results } = args;
  const documentColumns: TableProps<KbDocumentView>['columns'] = useMemo(
    () => [
      { title: t('kb.column.title'), dataIndex: 'title', ellipsis: true },
      { title: t('kb.column.source'), dataIndex: 'sourceType', width: 100 },
      {
        title: t('kb.column.chunks'),
        dataIndex: 'chunkCount',
        width: 110,
        render: (count: number, row: KbDocumentView) => (
          <Button size="small" type="link" onClick={() => void openChunks(row)}>
            {count}
          </Button>
        ),
      },
      {
        title: t('kb.column.createdAt'),
        dataIndex: 'createdAt',
        width: 170,
        render: (at: string) => when(at),
      },
      {
        title: t('common.actions'),
        key: 'actions',
        width: 90,
        render: (_: unknown, row: KbDocumentView) =>
          canManage ? (
            <Popconfirm
              title={t('kb.delete.confirm')}
              description={t('kb.delete.description')}
              okButtonProps={{ danger: true }}
              onConfirm={() => void removeDocument(row.id)}
            >
              <Button size="small" danger>
                {t('common.delete')}
              </Button>
            </Popconfirm>
          ) : null,
      },
    ],
    [canManage, openChunks, removeDocument],
  );

  const datasetColumns: TableProps<KbDatasetView>['columns'] = useMemo(
    () => [
      { title: t('kb.dataset.name'), dataIndex: 'name', ellipsis: true },
      {
        title: t('kb.dataset.status'),
        dataIndex: 'status',
        width: 100,
        render: (status: string) => (
          <Tag>{t(`kb.dataset.status.${status}` as 'kb.dataset.status.ACTIVE')}</Tag>
        ),
      },
      { title: t('kb.dataset.topK'), dataIndex: 'topK', width: 80 },
      {
        title: t('kb.dataset.threshold'),
        dataIndex: 'scoreThreshold',
        width: 100,
        render: (value: number) => value.toFixed(2),
      },
      {
        title: t('kb.dataset.updatedAt'),
        dataIndex: 'updatedAt',
        width: 170,
        render: (at: string) => when(at),
      },
      {
        title: t('common.actions'),
        key: 'actions',
        width: 160,
        render: (_: unknown, row: KbDatasetView) => (
          <Space size={4}>
            <Button size="small" onClick={() => openDatasetModal(row)}>
              {t('kb.dataset.edit')}
            </Button>
            <Popconfirm
              title={t('kb.dataset.archive')}
              onConfirm={() => void archiveDataset(row)}
              disabled={row.id === DEFAULT_DATASET_ID || row.status !== 'ACTIVE'}
            >
              <Button
                size="small"
                danger
                disabled={row.id === DEFAULT_DATASET_ID || row.status !== 'ACTIVE'}
              >
                {t('kb.dataset.archive')}
              </Button>
            </Popconfirm>
          </Space>
        ),
      },
    ],
    [archiveDataset, openDatasetModal],
  );

  const benchColumns: TableProps<MergedHit>['columns'] = useMemo(() => {
    const latency = (mode: Mode) => {
      const result = results[mode];
      if (result === undefined) {
        return null;
      }
      return isFailure(result) ? (
        <Tag color="red">{result.code ?? t('kb.bench.failed')}</Tag>
      ) : (
        <Tag>{`${result.tookMillis} ms`}</Tag>
      );
    };
    return [
      { title: t('kb.bench.rank'), dataIndex: 'rank', width: 56 },
      {
        title: t('kb.bench.content'),
        dataIndex: 'content',
        ellipsis: true,
        render: (content: string) => (
          <Tooltip title={content}>
            <span>{content}</span>
          </Tooltip>
        ),
      },
      {
        title: t('kb.bench.source'),
        key: 'source',
        width: 200,
        ellipsis: true,
        render: (_: unknown, row: MergedHit) =>
          row.heading ? `${row.title} · ${row.heading}` : row.title,
      },
      ...MODES.map((mode) => ({
        title: (
          <Space size={4}>
            {mode}
            {latency(mode)}
          </Space>
        ),
        key: mode,
        width: 140,
        render: (_: unknown, row: MergedHit) => {
          const score = row.scores[mode];
          if (score === undefined) {
            return <Typography.Text type="secondary">—</Typography.Text>;
          }
          return (
            <Typography.Text
              strong={score === row.best}
              {...(score === row.best ? { type: 'success' as const } : {})}
            >
              {score.toFixed(3)}
            </Typography.Text>
          );
        },
      })),
    ];
  }, [results]);
  return { documentColumns, datasetColumns, benchColumns };
}
