// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Empty, Tag } from 'antd';
import type { PipelineArtifactView } from '../../../api/api';
import { ReadableTable } from '../../../components/ReadableTable';
import { t } from '../../../i18n/i18n';
import { artifactStatusKey, statusColor } from '../i18n/labels';

export function ArtifactsSection(props: {
  artifacts: PipelineArtifactView[];
  onShowManifest: (artifact: PipelineArtifactView) => void;
}) {
  return (
    <>
      <h3 className="lp-section-title" id="pipeline-artifacts">
        {t('pipelines.artifacts')}
      </h3>
      <ReadableTable
        rowKey="id"
        reading={props.artifacts}
        emptyText={<Empty description={t('pipelines.artifacts.empty')} />}
        columns={[
          { title: t('pipelines.field.buildNo'), dataIndex: 'buildNo' },
          {
            title: t('common.status'),
            dataIndex: 'status',
            render: (status: string) => (
              <Tag color={statusColor(status)}>{t(artifactStatusKey(status))}</Tag>
            ),
          },
          { title: t('common.bytes'), dataIndex: 'totalBytes' },
          {
            title: t('common.actions'),
            render: (_: unknown, row: PipelineArtifactView) => (
              <Button
                disabled={row.status !== 'AVAILABLE'}
                onClick={() => props.onShowManifest(row)}
              >
                {t('pipelines.manifest')}
              </Button>
            ),
          },
        ]}
        pagination={false}
      />
    </>
  );
}
