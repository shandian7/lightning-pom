import { Alert, Button, Card, Descriptions, Space, Tag, Typography } from 'antd';
import { useCallback, useMemo, useState } from 'react';
import {
  getPipelineGraph,
  isFailure,
  type PipelineDefinitionSnapshot,
  type PipelineGraphEdge,
  type PipelineGraphNode,
  type PipelineGraphView,
  type PipelineStageWrite,
} from '../../api/api';
import type { MessageKey } from '../../i18n/i18n';
import type { Reporter } from '../../components/FailureAlert';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { t } from '../../i18n/i18n';
import { criticalPath, isTerminalEdgeWhen } from './graphModel';
import { PipelineGraphCanvas, type CanvasNode } from './PipelineGraphCanvas';

function layoutRunGraph(
  graph: PipelineGraphView,
  expanded: Set<string>,
): { nodes: CanvasNode[]; instanceCounts: Map<string, number> } {
  const columns = new Map<number, PipelineGraphNode[]>();
  for (const node of graph.nodes) {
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
          ? `${t('pipelines.instance')} ${node.instanceIndex} · ${node.status}`
          : `${node.kind} · ${node.status}`,
        status: node.status,
        parentId: node.parentId,
        badges,
        blocked,
        tooltip: [
          `${node.stageKey} · ${node.kind} · ${node.status}`,
          node.durationMillis !== null ? `${node.durationMillis} ms` : null,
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
  report: Reporter;
  onInspectStage: (stageKey: string) => void;
}) {
  const onReadFailure = props.report('pipeline-graph');
  const [graph, setGraph] = useState<PipelineGraphView>({ nodes: [], edges: [] });
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [expanded, setExpanded] = useState<Set<string>>(new Set());

  const reload = useCallback(async () => {
    const answer = await getPipelineGraph(props.runId);
    if (
      isFailure(answer) ||
      !answer ||
      !Array.isArray(answer.nodes) ||
      !Array.isArray(answer.edges)
    ) {
      if (answer && isFailure(answer)) onReadFailure(answer);
      return false;
    }
    setGraph(answer);
    onReadFailure(null);
    return true;
  }, [props.runId, onReadFailure]);

  useLiveRefresh(reload, { active: props.active, subject: props.runId });

  const { nodes, instanceCounts } = useMemo(
    () => layoutRunGraph(graph, expanded),
    [graph, expanded],
  );
  const selected = graph.nodes.find((node) => node.id === selectedId) ?? null;
  const path = useMemo(() => {
    const stages: PipelineStageWrite[] = (props.snapshot?.stages ?? []).map((stage) => ({
      ...stage,
      ...(stage.orchestration ?? {}),
      config: { ...stage.config },
    }));
    return criticalPath(stages);
  }, [props.snapshot]);
  const criticalIds = graph.nodes
    .filter((node) => path.includes(node.stageKey))
    .map((node) => node.id);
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
        <PipelineGraphCanvas
          nodes={nodes}
          edges={graph.edges.map((edge) => ({
            id: edge.id,
            from: edge.from,
            to: edge.to,
            label: edgeLabel(edge),
            state: edge.state,
          }))}
          selectedIds={selectedId ? [selectedId] : []}
          onSelect={(ids) => setSelectedId(ids[0] ?? null)}
          criticalPathIds={criticalIds}
          readOnly
          label={`${t('pipelines.graph.title')} · ${t('pipelines.graph.criticalPath')}: ${path.join(' → ')}`}
        />
        {selected ? (
          <Card size="small" title={`${selected.stageKey} · ${selected.status}`}>
            <Space orientation="vertical" size={8} style={{ width: '100%' }}>
              <Space wrap>
                <Tag>{selected.kind}</Tag>
                <Tag>
                  {t('pipelines.graph.instances')}: {selected.instanceIndex}
                </Tag>
                <Tag>
                  {t('pipelines.graph.attempt')} {selected.currentAttempt}/{selected.maxAttempts}
                </Tag>
                {selected.durationMillis !== null ? (
                  <Tag>
                    {t('pipelines.graph.duration')}: {selected.durationMillis} ms
                  </Tag>
                ) : null}
                {selected.queueState ? <Tag>{selected.queueState}</Tag> : null}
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
                  { key: 'target', label: 'targetKey', children: selected.targetKey || '—' },
                  {
                    key: 'condition',
                    label: 'conditionResult',
                    children: selected.conditionResult ?? '—',
                  },
                  { key: 'join', label: 'joinResult', children: selected.joinResult ?? '—' },
                  { key: 'subrun', label: 'subRunId', children: selected.subRunId ?? '—' },
                ]}
              />
              {incomingEdges.length ? (
                <div>
                  <Typography.Text strong>{t('pipelines.graph.whyNotRun')}</Typography.Text>
                  <ul style={{ margin: '4px 0 0', paddingLeft: 18 }}>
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
              <Typography.Text strong>outputs</Typography.Text>
              <pre style={{ maxHeight: 160, overflow: 'auto', margin: 0 }}>
                {JSON.stringify(selected.outputs, null, 2)}
              </pre>
              <Space>
                <Button onClick={() => props.onInspectStage(selected.stageKey)}>
                  {t('pipelines.logs')}
                </Button>
                <Button
                  onClick={() =>
                    document
                      .getElementById('pipeline-artifacts')
                      ?.scrollIntoView({ behavior: 'smooth' })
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
