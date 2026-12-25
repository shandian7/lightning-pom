// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Popconfirm, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import { IdentifierText } from '../../components/IdentifierText';
import { when } from '../../utils/time';
import {
  repositoryUrl,
  repositoryUsername,
  type BuildConfigView,
  type BuildRepositoryView,
} from '../../api/api';
import { t, type MessageKey } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';

/**
 * The two tables' columns. The config's action column reads its repository's URL through the id→repository
 * map the screen keeps, and every write hands back to the screen's handlers - the factories stay dumb.
 */
export function repositoryColumns(handlers: {
  busy: string | null;
  onDelete: (repository: BuildRepositoryView) => void;
}): TableProps<BuildRepositoryView>['columns'] {
  return [
    {
      title: t('builds.repositories.kind'),
      dataIndex: 'kind',
      key: 'kind',
      width: 80,
      render: (kind: BuildRepositoryView['kind']) => (
        <Tag color={kind === 'SVN' ? 'purple' : 'blue'}>
          {t(`builds.repoKind.${kind}` as MessageKey)}
        </Tag>
      ),
    },
    {
      title: t('builds.repositories.url'),
      key: 'url',
      ellipsis: true,
      render: (_: unknown, repository: BuildRepositoryView) => repositoryUrl(repository),
    },
    {
      title: t('builds.repositories.username'),
      key: 'username',
      width: 140,
      render: (_: unknown, repository: BuildRepositoryView) => repositoryUsername(repository),
    },
    {
      title: t('builds.repositories.createdAt'),
      dataIndex: 'createdAtEpochMillis',
      key: 'createdAt',
      width: 170,
      render: (value: string) => when(value),
    },
    {
      title: t('builds.repositories.createdBy'),
      dataIndex: 'createdBy',
      key: 'createdBy',
      width: 140,
      render: (value: string, row: BuildRepositoryView) => (
        <IdentifierText id={value} label={row.createdByName} />
      ),
    },
    {
      title: t('common.actions'),
      key: 'actions',
      width: 110,
      render: (_: unknown, repository: BuildRepositoryView) => (
        <Can action="MANAGE_BUILD_REPOSITORY">
          <Popconfirm
            title={t('builds.repositories.delete')}
            description={t('builds.repositories.deleteConfirm')}
            okText={t('builds.repositories.delete')}
            cancelText={t('common.rethink')}
            onConfirm={() => handlers.onDelete(repository)}
          >
            <Button size="small" danger loading={handlers.busy === `repository:${repository.id}`}>
              {t('builds.repositories.delete')}
            </Button>
          </Popconfirm>
        </Can>
      ),
    },
  ];
}

export function configColumns(handlers: {
  busy: string | null;
  repositoryById: Map<string, BuildRepositoryView>;
  onOpen: (config: BuildConfigView) => void;
}): TableProps<BuildConfigView>['columns'] {
  return [
    { title: t('builds.configs.name'), dataIndex: 'name', key: 'name', width: 180 },
    {
      title: t('builds.configs.type'),
      dataIndex: 'type',
      key: 'type',
      width: 100,
      render: (type: BuildConfigView['type']) => (
        <Tag>{t(`builds.configType.${type}` as MessageKey)}</Tag>
      ),
    },
    {
      title: t('builds.configs.repository'),
      dataIndex: 'repositoryId',
      key: 'repositoryId',
      ellipsis: true,
      render: (id: string) => {
        const repository = handlers.repositoryById.get(id);
        return repository === undefined ? '—' : repositoryUrl(repository);
      },
    },
    { title: t('builds.configs.branch'), dataIndex: 'branch', key: 'branch', width: 130 },
    {
      title: t('builds.configs.artifactPaths'),
      dataIndex: 'artifactPaths',
      key: 'artifactPaths',
      width: 120,
      render: (paths: string[]) => paths.length,
    },
    {
      title: t('builds.configs.retentionDays'),
      dataIndex: 'retentionDays',
      key: 'retentionDays',
      width: 110,
    },
    {
      title: t('builds.configs.scheduleCron'),
      dataIndex: 'scheduleCron',
      key: 'scheduleCron',
      width: 140,
      render: (cron: string | null) =>
        cron === null ? '—' : <Typography.Text code>{cron}</Typography.Text>,
    },
    {
      title: t('builds.configs.updatedAt'),
      dataIndex: 'updatedAtEpochMillis',
      key: 'updatedAtEpochMillis',
      width: 170,
      render: (millis: number) => when(millis),
    },
    {
      title: t('common.actions'),
      key: 'open',
      width: 110,
      render: (_: unknown, config: BuildConfigView) => (
        <Button size="small" onClick={() => handlers.onOpen(config)}>
          {t('builds.open')}
        </Button>
      ),
    },
  ];
}
