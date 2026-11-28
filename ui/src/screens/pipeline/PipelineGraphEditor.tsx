import { Alert, Button, Space, Typography } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import type { PipelineStageWrite } from '../../api/api';
import { t } from '../../i18n/i18n';
import {
  cloneStagesForInsertion,
  graphEdges,
  layoutGraph,
  reconcileLayout,
  validateGraph,
  type GraphNode,
  type GraphPoint,
} from './graphModel';
import { PipelineGraphCanvas, type CanvasNode } from './PipelineGraphCanvas';

export function PipelineGraphEditor(props: {
  stages: PipelineStageWrite[];
  onChange: (stages: PipelineStageWrite[]) => void;
  onInspect: (stageKey: string | null) => void;
}) {
  const [nodes, setNodes] = useState<GraphNode[]>(() => layoutGraph(props.stages));
  const [selectedIds, setSelectedIds] = useState<string[]>([]);
  const [clipboard, setClipboard] = useState<PipelineStageWrite[]>([]);
  const issues = validateGraph(props.stages);

  useEffect(() => {
    setNodes((current) => reconcileLayout(props.stages, current));
    setSelectedIds((current) =>
      current.filter((id) => props.stages.some((stage) => stage.stageKey === id)),
    );
  }, [props.stages]);

  const select = useCallback(
    (ids: string[]) => {
      setSelectedIds(ids);
      props.onInspect(ids.length === 1 ? (ids[0] ?? null) : null);
    },
    [props],
  );

  const copy = useCallback(() => {
    const keys = new Set(selectedIds);
    setClipboard(structuredClone(props.stages.filter((stage) => keys.has(stage.stageKey))));
  }, [props.stages, selectedIds]);

  const paste = useCallback(() => {
    if (clipboard.length === 0) return;
    const reserved = new Set(props.stages.map((stage) => stage.stageKey));
    const inserted = cloneStagesForInsertion(clipboard, reserved);
    props.onChange([...props.stages, ...inserted]);
    setSelectedIds(inserted.map((stage) => stage.stageKey));
    props.onInspect(inserted.length === 1 ? (inserted[0]?.stageKey ?? null) : null);
  }, [clipboard, props]);

  const remove = useCallback(() => {
    const keys = new Set(selectedIds);
    if (keys.size === 0) return;
    props.onChange(
      props.stages
        .filter((stage) => !keys.has(stage.stageKey))
        .map((stage) => ({
          ...stage,
          dependsOn: (stage.dependsOn ?? []).filter((dependency) => !keys.has(dependency.stageKey)),
        })),
    );
    select([]);
  }, [props, select, selectedIds]);

  useEffect(() => {
    const keydown = (event: KeyboardEvent) => {
      const target = event.target as HTMLElement | null;
      if (
        target &&
        (['INPUT', 'TEXTAREA', 'SELECT'].includes(target.tagName) || target.isContentEditable)
      )
        return;
      if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 'c') {
        event.preventDefault();
        copy();
      } else if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 'v') {
        event.preventDefault();
        paste();
      } else if (event.key === 'Delete' || event.key === 'Backspace') {
        event.preventDefault();
        remove();
      }
    };
    window.addEventListener('keydown', keydown);
    return () => window.removeEventListener('keydown', keydown);
  }, [copy, paste, remove]);

  const canvasNodes: CanvasNode[] = nodes.map((node) => ({
    id: node.id,
    x: node.x,
    y: node.y,
    title: node.stage.stageKey,
    subtitle: node.stage.kind,
  }));

  return (
    <div className="pipeline-workbench">
      <div className="pipeline-workbench-toolbar">
        <Space wrap>
          <Button onClick={() => setNodes(layoutGraph(props.stages))}>
            {t('pipelines.graph.autoLayout')}
          </Button>
          <Button disabled={selectedIds.length === 0} onClick={copy}>
            {t('pipelines.graph.copy')}
          </Button>
          <Button disabled={clipboard.length === 0} onClick={paste}>
            {t('pipelines.graph.paste')}
          </Button>
          <Button danger disabled={selectedIds.length === 0} onClick={remove}>
            {t('common.delete')}
          </Button>
        </Space>
      </div>
      <div className="pipeline-workbench-grid">
        <PipelineGraphCanvas
          nodes={canvasNodes}
          edges={graphEdges(props.stages)}
          selectedIds={selectedIds}
          onSelect={select}
          onMove={(positions: Record<string, GraphPoint>) =>
            setNodes((current) =>
              current.map((node) => ({ ...node, ...(positions[node.id] ?? {}) })),
            )
          }
          onConnect={(from, to) =>
            props.onChange(
              props.stages.map((stage) =>
                stage.stageKey === to &&
                !(stage.dependsOn ?? []).some((dependency) => dependency.stageKey === from)
                  ? {
                      ...stage,
                      dependsOn: [
                        ...(stage.dependsOn ?? []),
                        { stageKey: from, when: 'ON_SUCCESS' },
                      ],
                    }
                  : stage,
              ),
            )
          }
          label={t('pipelines.graph.title')}
        />
        <div className="pipeline-validation" aria-live="polite">
          <strong>{t('pipelines.graph.validation')}</strong>
          {issues.length === 0 ? (
            <Typography.Text type="success">{t('pipelines.graph.valid')}</Typography.Text>
          ) : null}
          {issues.map((issue) => (
            <Alert
              key={`${issue.level}:${issue.stageKey ?? ''}:${issue.message}`}
              type={issue.level === 'error' ? 'error' : 'warning'}
              showIcon
              title={issue.message}
            />
          ))}
        </div>
      </div>
    </div>
  );
}
