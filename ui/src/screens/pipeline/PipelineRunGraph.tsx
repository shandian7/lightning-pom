// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Button, Card, Space, Tag, Typography } from 'antd';
import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  getPipelineGraph,
  isFailure,
  type PipelineDefinitionSnapshot,
  type PipelineGraphEdge,
  type PipelineGraphView,
  type PipelineRunView,
  type PipelineStageWrite,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { useReadFailure } from '../../hooks/useReadFailure';
import { t } from '../../i18n/i18n';
import { criticalPath } from './graphModel';
import { PipelineGraphCanvas } from './PipelineGraphCanvas';
import { RunGraphDetail } from './RunGraphDetail';
import { triggerSourceKey } from './i18n/labels';
import { edgeLabel, layoutRunGraph } from './runGraphLayout';

const VIRTUALIZE_AFTER = 150;
const WINDOW_COLUMNS = 20;

export function PipelineRunGraph(props: {
  runId: string;
  active: boolean;
  snapshot: PipelineDefinitionSnapshot | null;
  run?: PipelineRunView | null;
  onInspectStage: (stageKey: string) => void;
}) {
  const onReadFailure = useReport('pipeline-graph');
  const [readFailure, setReadFailure] = useReadFailure();
  const [graph, setGraph] = useState<PipelineGraphView>({ nodes: [], edges: [] });
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [expanded, setExpanded] = useState<Set<string>>(new Set());
  const [windowStart, setWindowStart] = useState<number | null>(0);

  const reload = useCallback(async () => {
    const answer = await getPipelineGraph(props.runId);
    if (
      isFailure(answer) ||
      !answer ||
      !Array.isArray(answer.nodes) ||
      !Array.isArray(answer.edges)
    ) {
      if (answer && isFailure(answer)) {
        setReadFailure(answer);
        onReadFailure(escalatedFailure([answer]));
      }
      return false;
    }
    setReadFailure(null);
    setGraph(answer);
    onReadFailure(null);
    return true;
  }, [props.runId, onReadFailure, setReadFailure]);

  const { refresh } = useLiveRefresh(reload, { active: props.active, subject: props.runId });

  useEffect(() => {
    setWindowStart(0);
  }, [props.runId]);

  const positions = useMemo(
    () =>
      [...new Set(graph.nodes.map((node) => node.positionIndex))].sort(
        (left, right) => left - right,
      ),
    [graph.nodes],
  );
  const virtual = graph.nodes.length > VIRTUALIZE_AFTER;
  const visiblePositions = useMemo(() => {
    if (!virtual || windowStart == null) return null;
    return new Set(positions.slice(windowStart, windowStart + WINDOW_COLUMNS));
  }, [virtual, windowStart, positions]);
  const { nodes, instanceCounts } = useMemo(
    () => layoutRunGraph(graph, expanded, visiblePositions),
    [graph, expanded, visiblePositions],
  );
  const visibleIds = useMemo(() => new Set(nodes.map((node) => node.id)), [nodes]);
  const visibleEdges = useMemo(
    () => graph.edges.filter((edge) => visibleIds.has(edge.from) && visibleIds.has(edge.to)),
    [graph.edges, visibleIds],
  );
  const canvasEdges = useMemo(
    () =>
      visibleEdges.map((edge) => ({
        id: edge.id,
        from: edge.from,
        to: edge.to,
        label: edgeLabel(edge),
        state: edge.state,
      })),
    [visibleEdges],
  );
  const selectedIds = useMemo(() => (selectedId ? [selectedId] : []), [selectedId]);
  const selectNode = useCallback((ids: string[]) => setSelectedId(ids[0] ?? null), []);
  const selected = graph.nodes.find((node) => node.id === selectedId) ?? null;
  const path = useMemo(() => {
    const stages: PipelineStageWrite[] = (props.snapshot?.stages ?? []).map((stage) => ({
      ...stage,
      ...(stage.orchestration ?? {}),
      config: { ...stage.config },
    }));
    return criticalPath(stages);
  }, [props.snapshot]);
  const criticalIds = useMemo(
    () => graph.nodes.filter((node) => path.includes(node.stageKey)).map((node) => node.id),
    [graph.nodes, path],
  );
  const selectedStageDefinition = selected
    ? ((props.snapshot?.stages ?? []).find((stage) => stage.stageKey === selected.stageKey) ?? null)
    : null;
  const approvalQuorum = selectedStageDefinition?.orchestration?.approval?.quorum ?? null;
  const incomingEdges = selected ? graph.edges.filter((edge) => edge.to === selected.id) : [];
  const upstreamStatus = (edge: PipelineGraphEdge): string | null =>
    graph.nodes.find((node) => node.id === edge.from)?.status ?? null;

  const toggleExpanded = (parentId: string) =>
    setExpanded((current) => {
      const next = new Set(current);
      if (next.has(parentId)) next.delete(parentId);
      else next.add(parentId);
      return next;
    });

  return (
    <Card size="small" title={t('pipelines.graph.title')}>
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        <InlineFailures failures={[readFailure]} onRetry={() => void refresh()} />
        {props.run ? (
          <Space wrap size={8}>
            <Tag>{t(triggerSourceKey(props.run.triggerSource))}</Tag>
            {props.run.executionMode === 'DRY_RUN' ? (
              <Tag color="gold">{t('pipelines.graph.dryRun')}</Tag>
            ) : null}
            {props.run.parentRunId ? (
              <Tag>
                {t('pipelines.graph.parentRun')}:{' '}
                <Typography.Link
                  href={`#/pipelines/runs/${props.run.definitionId}/${props.run.parentRunId}`}
                >
                  {props.run.parentRunId}
                </Typography.Link>
              </Tag>
            ) : null}
            {props.run.rootRunId && props.run.rootRunId !== props.run.id ? (
              <Tag>
                {t('pipelines.graph.rootRun')}:{' '}
                <Typography.Link
                  href={`#/pipelines/runs/${props.run.definitionId}/${props.run.rootRunId}`}
                >
                  {props.run.rootRunId}
                </Typography.Link>
              </Tag>
            ) : null}
            <Tag>
              {t('pipelines.graph.callDepth')}: {props.run.callDepth}
            </Tag>
            <Tag>
              {t('pipelines.graph.chainDepth')}: {props.run.chainDepth}
            </Tag>
          </Space>
        ) : null}
        {virtual ? (
          <Space wrap>
            <Typography.Text type="secondary">
              {t('pipelines.graph.windowCount', {
                visible: nodes.length,
                total: graph.nodes.length,
              })}
            </Typography.Text>
            <Button
              disabled={windowStart == null || windowStart === 0}
              onClick={() =>
                setWindowStart((current) =>
                  current == null ? 0 : Math.max(0, current - WINDOW_COLUMNS),
                )
              }
            >
              {t('pipelines.graph.windowPrev')}
            </Button>
            <Button
              disabled={windowStart == null || windowStart + WINDOW_COLUMNS >= positions.length}
              onClick={() =>
                setWindowStart((current) => (current == null ? 0 : current + WINDOW_COLUMNS))
              }
            >
              {t('pipelines.graph.windowNext')}
            </Button>
            <Button onClick={() => setWindowStart(null)}>{t('pipelines.graph.windowAll')}</Button>
          </Space>
        ) : null}
        <PipelineGraphCanvas
          nodes={nodes}
          edges={canvasEdges}
          selectedIds={selectedIds}
          onSelect={selectNode}
          criticalPathIds={criticalIds}
          readOnly
          label={`${t('pipelines.graph.title')} · ${t('pipelines.graph.criticalPath')}: ${path.join(' → ')}`}
        />
        {selected ? (
          <RunGraphDetail
            selected={selected}
            approvalQuorum={approvalQuorum}
            incomingEdges={incomingEdges}
            upstreamStatus={upstreamStatus}
            instanceCounts={instanceCounts}
            expanded={expanded}
            onInspectStage={props.onInspectStage}
            onToggleExpanded={toggleExpanded}
          />
        ) : (
          <Alert type="info" showIcon title={t('pipelines.graph.title')} />
        )}
      </Space>
    </Card>
  );
}
