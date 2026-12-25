// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button } from 'antd';
import type {
  PipelineRunStatus,
  PipelineRunSummaryView,
  PipelineTriggerSource,
} from '../../api/api';
import { ReadableTable } from '../../components/ReadableTable';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';
import { triggerSourceKey } from './i18n/labels';
import { PipelineStatusTag } from './PipelineStatusTag';

/** Recent runs of a pipeline definition, newest first. */
export function PipelineDefinitionHistoryTable(props: {
  history: PipelineRunSummaryView[];
  loading: boolean;
  onRun: (id: string) => void;
}) {
  return (
    <>
      <h3 className="lp-section-title">{t('pipelines.history')}</h3>
      <ReadableTable
        tableId="pipeline-history"
        rowKey="runNo"
        loading={props.loading}
        reading={props.history}
        emptyText={t('pipelines.history.empty')}
        columns={[
          { title: t('pipelines.runNo'), dataIndex: 'runNo' },
          {
            title: t('common.status'),
            dataIndex: 'status',
            render: (status: PipelineRunStatus) => <PipelineStatusTag status={status} />,
          },
          {
            title: t('pipelines.field.triggerSource'),
            dataIndex: 'triggerSource',
            render: (value: PipelineTriggerSource) => t(triggerSourceKey(value)),
          },
          {
            title: t('pipelines.field.startedAt'),
            dataIndex: 'startedAtEpochMillis',
            render: (value: number) => when(value),
          },
          {
            title: t('common.actions'),
            render: (_: unknown, row: PipelineRunSummaryView) => {
              const id = row.id;
              return id ? (
                <Button onClick={() => props.onRun(id)}>{t('common.detail')}</Button>
              ) : null;
            },
          },
        ]}
        pagination={false}
      />
    </>
  );
}
