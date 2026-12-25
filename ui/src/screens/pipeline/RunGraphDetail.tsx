// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Card, Descriptions, Space, Tag, Typography } from 'antd';
import type { PipelineGraphEdge, PipelineGraphNode } from '../../api/api';
import { t } from '../../i18n/i18n';
import { scrollElementIntoView } from '../../utils/scroll';
import { formatDuration } from '../../utils/time';
import { queueStateKey, runStatusKey, stageKindKey } from './i18n/labels';
import { translateBlocking, whenLabel } from './runGraphLayout';

export function RunGraphDetail(props: {
  selected: PipelineGraphNode;
  approvalQuorum: number | null;
  incomingEdges: PipelineGraphEdge[];
  upstreamStatus: (edge: PipelineGraphEdge) => string | null;
  instanceCounts: Map<string, number>;
  expanded: Set<string>;
  onInspectStage: (stageKey: string) => void;
  onToggleExpanded: (parentId: string) => void;
}) {
  const { selected, approvalQuorum, incomingEdges, upstreamStatus, instanceCounts, expanded } =
    props;
  return (
    <Card size="small" title={`${selected.stageKey} · ${t(runStatusKey(selected.status))}`}>
      <Space orientation="vertical" size={8} style={{ width: '100%' }}>
        <Space wrap>
          <Tag>{t(stageKindKey(selected.kind))}</Tag>
          <Tag>
            {t('pipelines.graph.instances')}: {selected.instanceIndex}
          </Tag>
          <Tag>
            {t('pipelines.graph.attempt')} {selected.currentAttempt}/{selected.maxAttempts}
          </Tag>
          {selected.durationMillis !== null ? (
            <Tag>
              {t('pipelines.graph.duration')}: {formatDuration(selected.durationMillis)}
            </Tag>
          ) : null}
          {selected.queueState ? <Tag>{t(queueStateKey(selected.queueState))}</Tag> : null}
          {selected.subRunTenantId ? <Tag color="purple">{selected.subRunTenantId}</Tag> : null}
          {selected.status === 'WAITING_APPROVAL' && approvalQuorum !== null ? (
            <Tag color="orange">
              {t('pipelines.approval.quorum')}: {approvalQuorum}
            </Tag>
          ) : null}
          {selected.blockingReason ? (
            <Tag color="orange">{translateBlocking(selected.blockingReason)}</Tag>
          ) : null}
        </Space>
        <Descriptions
          column={2}
          size="small"
          items={[
            {
              key: 'target',
              label: t('pipelines.field.targetKey'),
              children: selected.targetKey || '—',
            },
            {
              key: 'condition',
              label: t('pipelines.field.conditionResult'),
              children: selected.conditionResult ?? '—',
            },
            {
              key: 'join',
              label: t('pipelines.field.joinResult'),
              children: selected.joinResult ?? '—',
            },
            {
              key: 'subrun',
              label: t('pipelines.field.subRunId'),
              children:
                selected.subRunId && selected.subRunDefinitionId ? (
                  <a href={`#/pipelines/runs/${selected.subRunDefinitionId}/${selected.subRunId}`}>
                    {selected.subRunId}
                  </a>
                ) : (
                  (selected.subRunId ?? '—')
                ),
            },
          ]}
        />
        {incomingEdges.length ? (
          <div>
            <Typography.Text strong>{t('pipelines.graph.whyNotRun')}</Typography.Text>
            <ul
              style={{
                margin: 'var(--lp-space-1) 0 0',
                paddingLeft: 'calc(var(--lp-space-4) + 2px)',
              }}
            >
              {incomingEdges.map((edge) => (
                <li key={edge.id}>
                  {edge.fromStageKey} — {whenLabel(edge.when)} ·{' '}
                  {edge.state === 'WAITING'
                    ? t('pipelines.graph.edgeWaiting')
                    : t('pipelines.graph.edgeTerminal')}
                  {upstreamStatus(edge) ? ` · ${upstreamStatus(edge)}` : ''}
                </li>
              ))}
              {selected.blockingReason ? (
                <li>{translateBlocking(selected.blockingReason)}</li>
              ) : null}
            </ul>
          </div>
        ) : null}
        <Typography.Text strong>{t('pipelines.field.outputs')}</Typography.Text>
        <pre style={{ maxHeight: 160, overflow: 'auto', margin: 'var(--lp-space-0)' }}>
          {JSON.stringify(selected.outputs, null, 2)}
        </pre>
        <Space>
          <Button onClick={() => props.onInspectStage(selected.stageKey)}>
            {t('pipelines.logs')}
          </Button>
          <Button
            onClick={() => scrollElementIntoView(document.getElementById('pipeline-artifacts'))}
          >
            {t('pipelines.artifacts')}
          </Button>
          {!selected.parentId && (instanceCounts.get(selected.id) ?? 0) > 0 ? (
            <Button onClick={() => props.onToggleExpanded(selected.id)}>
              {expanded.has(selected.id)
                ? t('pipelines.graph.collapseInstances')
                : t('pipelines.graph.expandInstances')}
            </Button>
          ) : null}
        </Space>
      </Space>
    </Card>
  );
}
