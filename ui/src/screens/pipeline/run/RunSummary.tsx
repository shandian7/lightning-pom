// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Collapse, Descriptions, Typography } from 'antd';
import type { PipelineRunView } from '../../../api/api';
import { t } from '../../../i18n/i18n';
import { when } from '../../../utils/time';
import { PipelineStatusTag } from '../PipelineStatusTag';
import { executionModeKey, triggerSourceKey } from '../i18n/labels';

export function RunSummary({ run }: { run: PipelineRunView }) {
  return (
    <>
      {run.status === 'ABNORMAL' ? <Alert type="error" title={t('pipelines.abnormal')} /> : null}
      {run.executionMode === 'DRY_RUN' ? <Alert type="info" title={t('pipelines.dryRun')} /> : null}
      <Descriptions
        column={2}
        items={[
          {
            key: 'status',
            label: t('common.status'),
            children: <PipelineStatusTag status={run.status} />,
          },
          {
            key: 'trigger',
            label: t('pipelines.field.triggerSource'),
            children: t(triggerSourceKey(run.triggerSource)),
          },
          { key: 'actor', label: t('pipelines.field.triggeredBy'), children: run.triggeredBy },
          {
            key: 'mode',
            label: t('pipelines.field.executionMode'),
            children: t(executionModeKey(run.executionMode)),
          },
          {
            key: 'parent',
            label: t('pipelines.field.parentRunId'),
            children: run.parentRunId ?? '—',
          },
          {
            key: 'root',
            label: t('pipelines.field.rootRunId'),
            children: run.rootRunId ?? '—',
          },
          {
            key: 'chainDepth',
            label: t('pipelines.field.chainDepth'),
            children: run.chainDepth,
          },
          {
            key: 'callDepth',
            label: t('pipelines.field.callDepth'),
            children: run.callDepth,
          },
          {
            key: 'started',
            label: t('pipelines.field.startedAt'),
            children: when(run.startedAtEpochMillis),
          },
          {
            key: 'ended',
            label: t('pipelines.field.endedAt'),
            children: when(run.endedAtEpochMillis),
          },
          {
            key: 'error',
            label: t('pipelines.field.errorCode'),
            children: run.errorCode ?? '—',
          },
        ]}
      />
    </>
  );
}

export function DefinitionSnapshot({ run }: { run: PipelineRunView }) {
  return (
    <Collapse
      items={[
        {
          key: 'snapshot',
          label: t('pipelines.snapshot'),
          children: (
            <>
              <Typography.Text type="secondary">
                {run.definitionSnapshot.name} · v{run.definitionSnapshot.definitionVersion} ·{' '}
                {run.definitionSnapshot.stages.length} {t('pipelines.stages')}
              </Typography.Text>
              <pre>{JSON.stringify(run.definitionSnapshot, null, 2)}</pre>
            </>
          ),
        },
      ]}
    />
  );
}
