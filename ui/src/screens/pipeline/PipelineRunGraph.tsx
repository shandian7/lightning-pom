import { Alert, Button, Card, Descriptions, Space, Tag, Typography } from 'antd';
import { useCallback, useMemo, useState } from 'react';
import {
  getPipelineGraph,
  isFailure,
  type PipelineDefinitionSnapshot,
  type PipelineGraphNode,
  type PipelineGraphView,
  type PipelineStageWrite,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { t } from '../../i18n/i18n';
import { criticalPath } from './graphModel';
import { PipelineGraphCanvas, type CanvasNode } from './PipelineGraphCanvas';

function layoutRunGraph(graph: PipelineGraphView): CanvasNode[] {
  const columns = new Map<number, PipelineGraphNode[]>();
  for (const node of graph.nodes) {
    const rows = columns.get(node.positionIndex) ?? [];
    rows.push(node);
    columns.set(node.positionIndex, rows);
  }
  const nodes: CanvasNode[] = [];
  for (const [position, rows] of [...columns.entries()].sort(([left], [right]) => left - right)) {
    rows.sort((left, right) => {
      if (left.parentId === right.parentId) return left.instanceIndex - right.instanceIndex;
      return left.parentId ? 1 : -1;
    });
    rows.forEach((node, row) => {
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
      });
    });
  }
  return nodes;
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

  const nodes = useMemo(() => layoutRunGraph(graph), [graph]);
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

  return (
    <Card size="small" title={t('pipelines.graph.title')}>
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        <PipelineGraphCanvas
          nodes={nodes}
          edges={graph.edges}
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
                  attempt {selected.currentAttempt}/{selected.maxAttempts}
                </Tag>
                {selected.durationMillis !== null ? <Tag>{selected.durationMillis} ms</Tag> : null}
                {selected.queueState ? <Tag>{selected.queueState}</Tag> : null}
                {selected.blockingReason ? (
                  <Tag color="orange">{selected.blockingReason}</Tag>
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
