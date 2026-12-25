// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import type { PipelineChainEventState, PipelineChainEventView } from '../../api/api';
import { IdentifierText } from '../../components/IdentifierText';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';
import { chainEventStateKey, statusColor } from './i18n/labels';

/** The dispatch-event columns shared by the run and chain history tables. */
export function chainEventColumns(): NonNullable<TableProps<PipelineChainEventView>['columns']> {
  return [
    {
      title: t('pipelines.chains.events.state'),
      dataIndex: 'state',
      key: 'state',
      render: (state: PipelineChainEventState) => (
        <Tag color={statusColor(state)}>{t(chainEventStateKey(state))}</Tag>
      ),
    },
    {
      title: t('pipelines.chains.events.reason'),
      dataIndex: 'reason',
      key: 'reason',
      render: (reason: string | null) => reason ?? '—',
    },
    {
      title: t('pipelines.chains.events.downstream'),
      dataIndex: 'downstreamRunId',
      key: 'downstreamRunId',
      // The link names the downstream pipeline when this tenant owns that definition. A grant-based chain
      // points at a definition only the authorized projection may read, so there the run id stays as text.
      render: (runId: string | null, event: PipelineChainEventView) => {
        if (runId === null) return '—';
        return (
          <Typography.Link href={`#/pipelines/runs/${event.downstreamDefinitionId}/${runId}`}>
            {event.downstreamPipelineName ?? <IdentifierText id={runId} />}
          </Typography.Link>
        );
      },
    },
    {
      title: t('pipelines.chains.events.attempts'),
      dataIndex: 'attempts',
      key: 'attempts',
    },
    {
      title: t('pipelines.chains.events.created'),
      dataIndex: 'createdAtEpochMillis',
      key: 'createdAtEpochMillis',
      render: (value: number) => when(value),
    },
  ];
}
