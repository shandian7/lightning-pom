import { Alert, Button, Card, Descriptions, Space, Tag, Typography } from 'antd';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { scrollElementIntoView } from '../../utils/scroll';
import { formatDuration } from '../../utils/time';
import {
  getPipelineGraph,
  isFailure,
  type PipelineDefinitionSnapshot,
  type PipelineGraphEdge,
  type PipelineGraphNode,
  type PipelineGraphView,
  type PipelineRunView,
  type PipelineStageWrite,
} from '../../api/api';
import type { MessageKey } from '../../i18n/i18n';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { t } from '../../i18n/i18n';
import { criticalPath, isTerminalEdgeWhen } from './graphModel';
import { PipelineGraphCanvas, type CanvasNode } from './PipelineGraphCanvas';
import { queueStateKey, runStatusKey, stageKindKey, triggerSourceKey } from './i18n/labels';
import { useReadFailure } from '../../hooks/useReadFailure';

const VIRTUALIZE_AFTER = 150;
const WINDOW_COLUMNS = 20;

function layoutRunGraph(
  graph: PipelineGraphView,
  expanded: Set<string>,
  visiblePositions: Set<number> | null,
): { nodes: CanvasNode[]; instanceCounts: Map<string, number> } {
  const columns = new Map<number, PipelineGraphNode[]>();
  for (const node of graph.nodes) {
    if (visiblePositions && !visiblePositions.has(node.positionIndex)) continue;
    const rows = columns.get(node.positionIndex) ?? [];
    rows.push(node);
    columns.set(node.positionIndex, rows);
  }
  const instanceCounts = new Map<string, number>();
  for (const node of graph.nodes) {
    if (node.parentId) {
      instanceCounts.set(node.parentId, (instanceCounts.get(node.parentId) ?? 0) + 1);
    }
  }
  const nodes: CanvasNode[] = [];
  for (const [position, rows] of [...columns.entries()].sort(([left], [right]) => left - right)) {
    rows.sort((left, right) => {
      if (left.parentId === right.parentId) return left.instanceIndex - right.instanceIndex;
      return left.parentId ? 1 : -1;
    });
    const rendered = rows.filter((node) => !node.parentId || expanded.has(node.parentId));
    rendered.forEach((node, row) => {
      const blocked =
        node.blockingReason != null &&
        node.status !== 'RUNNING' &&
        node.status !== 'SUCCEEDED' &&
        node.status !== 'WAITING_APPROVAL';
      const badges = [];
      if (!node.parentId && (instanceCounts.get(node.id) ?? 0) > 0) {
        badges.push('INSTANCES');
      }
      if (node.status === 'WAITING_APPROVAL') badges.push('APPROVAL');
      if (node.currentAttempt > 1) badges.push('RETRY');
      if (node.subRunId) badges.push('SUB');
      nodes.push({
        id: node.id,
        x: position * 256 + (node.parentId ? 28 : 0),
        y: row * 96,
        title: node.stageKey,
        subtitle: node.parentId
          ? `${t('pipelines.instance')} ${node.instanceIndex} · ${t(runStatusKey(node.status))}`
          : `${t(stageKindKey(node.kind))} · ${t(runStatusKey(node.status))}`,
        status: node.status,
        parentId: node.parentId,
        badges,
        blocked,
        tooltip: [
          `${node.stageKey} · ${t(stageKindKey(node.kind))} · ${t(runStatusKey(node.status))}`,
          node.durationMillis !== null ? formatDuration(node.durationMillis) : null,
          node.blockingReason ? translateBlocking(node.blockingReason) : null,
          !node.parentId && (instanceCounts.get(node.id) ?? 0) > 0
            ? t('pipelines.graph.instanceCount', {
                count: instanceCounts.get(node.id) ?? 0,
              })
            : null,
        ]
          .filter(Boolean)
          .join(' · '),
      });
    });
  }
  return { nodes, instanceCounts };
}

function translateBlocking(token: string): string {
  if (!token) return '';
  return t(`pipelines.graph.block.${token}` as MessageKey);
}

function edgeLabel(edge: PipelineGraphEdge): string {
  return edge.when;
}

function whenLabel(when: string): string {
  return isTerminalEdgeWhen(when) ? t(`pipelines.graph.when.${when}` as MessageKey) : when;
}

export function PipelineRunGraph(props: {
  runId: string;
  active: boolean;
  snapshot: PipelineDefinitionSnapshot | null;
  run?: PipelineRunView | null;
  report: Reporter;
  onInspectStage: (stageKey: string) => void;
}) {
  const onReadFailure = props.report('pipeline-graph');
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
                {selected.subRunTenantId ? (
                  <Tag color="purple">{selected.subRunTenantId}</Tag>
                ) : null}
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
                        <a
                          href={`#/pipelines/runs/${selected.subRunDefinitionId}/${selected.subRunId}`}
                        >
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
                  onClick={() =>
                    scrollElementIntoView(document.getElementById('pipeline-artifacts'))
                  }
                >
                  {t('pipelines.artifacts')}
                </Button>
                {!selected.parentId && (instanceCounts.get(selected.id) ?? 0) > 0 ? (
                  <Button onClick={() => toggleExpanded(selected.id)}>
                    {expanded.has(selected.id)
                      ? t('pipelines.graph.collapseInstances')
                      : t('pipelines.graph.expandInstances')}
                  </Button>
                ) : null}
              </Space>
            </Space>
          </Card>
        ) : (
          <Alert type="info" showIcon title={t('pipelines.graph.title')} />
        )}
      </Space>
    </Card>
  );
}
