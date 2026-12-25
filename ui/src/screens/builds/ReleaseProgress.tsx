// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Descriptions, Empty, Space, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import type { BuildReleaseTargetView, BuildReleaseView } from '../../api/api';
import { IdentifierText } from '../../components/IdentifierText';
import { ReadableTable } from '../../components/ReadableTable';
import { RELEASE_STATUS_COLOR } from './constants';
import { t, type MessageKey } from '../../i18n/i18n';

/** The release-target table's columns; the agent column resolves ids through the screen's roster. */
export function releaseTargetColumns(
  agentName: (id: string) => string,
): TableProps<BuildReleaseTargetView>['columns'] {
  return [
    {
      title: t('builds.release.target'),
      dataIndex: 'agentId',
      render: (id: string) => agentName(id),
    },
    {
      title: t('builds.release.root'),
      dataIndex: 'rootId',
      render: (rootId: string) => <IdentifierText id={rootId} copyable />,
    },
    {
      title: t('builds.release.path'),
      dataIndex: 'targetPath',
    },
    {
      title: t('builds.release.status'),
      dataIndex: 'status',
      render: (status: BuildReleaseTargetView['status']) => (
        <Tag color={RELEASE_STATUS_COLOR[status]}>
          {t(`builds.releaseStatus.${status}` as MessageKey)}
        </Tag>
      ),
    },
    {
      title: t('builds.release.count'),
      dataIndex: 'artifactCount',
    },
    {
      title: t('builds.release.failure'),
      dataIndex: 'failureReason',
      render: (reason: string | null) => reason ?? '—',
    },
  ];
}

/** The modal footer: submit/close while the release is being shaped, close-only once it is in flight. */
export function releaseModalFooter(props: {
  shaping: boolean;
  submitting: boolean;
  onCancel: () => void;
  onSubmit: () => void;
  onClose: () => void;
}) {
  if (props.shaping) {
    return [
      <Button key="cancel" onClick={props.onCancel}>
        {t('common.cancel')}
      </Button>,
      <Button key="submit" type="primary" loading={props.submitting} onClick={props.onSubmit}>
        {t('builds.release.submit')}
      </Button>,
    ];
  }
  return [
    <Button key="close" onClick={props.onClose}>
      {t('common.close')}
    </Button>,
  ];
}

/** The in-flight view: the release's own facts, its per-target outcomes, and a plain running/closed line. */
export function ReleaseProgress(props: {
  release: BuildReleaseView | null;
  agentName: (id: string) => string;
}) {
  const release = props.release;
  return (
    <Space orientation="vertical" size={12} style={{ width: '100%' }}>
      {release === null ? (
        <Typography.Text type="secondary">{t('builds.release.running')}</Typography.Text>
      ) : (
        <>
          <Descriptions
            column={2}
            size="small"
            bordered
            items={[
              {
                label: t('builds.release.status'),
                children: (
                  <Tag color={RELEASE_STATUS_COLOR[release.status]}>
                    {t(`builds.releaseStatus.${release.status}` as MessageKey)}
                  </Tag>
                ),
              },
              {
                label: t('builds.release.counts', {
                  succeeded: release.succeededCount,
                  failed: release.failedCount,
                }),
                children: (
                  <>
                    {release.succeededCount + release.failedCount} / {release.targetCount}
                  </>
                ),
              },
              { label: t('builds.release.count'), children: release.artifactCount },
              { label: t('builds.release.bytes'), children: release.artifactBytes },
              {
                label: t('builds.release.failure'),
                span: 2,
                children: release.failureReason ?? '—',
              },
              {
                label: t('builds.release.detail'),
                span: 2,
                children: release.failureDetail ?? '—',
              },
            ]}
          />
          <ReadableTable
            tableUi={false}
            size="small"
            rowKey="id"
            pagination={false}
            columns={releaseTargetColumns(props.agentName)}
            reading={release.targets}
            emptyText={
              <Empty
                image={Empty.PRESENTED_IMAGE_SIMPLE}
                description={t('builds.release.targetsEmpty')}
              />
            }
            scroll={{ x: 560 }}
          />
          {release.status === 'RUNNING' ? (
            <Typography.Text type="secondary">{t('builds.release.running')}</Typography.Text>
          ) : (
            <Typography.Text type="secondary">{t('builds.release.closed')}</Typography.Text>
          )}
        </>
      )}
    </Space>
  );
}
