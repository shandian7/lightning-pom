import { DeleteOutlined, RedoOutlined, UndoOutlined } from '@ant-design/icons';
import { Alert, Button, Input, Select, Space, Typography } from 'antd';
import { memo, useCallback, useEffect, useMemo, useState } from 'react';
import type { PipelineStageWrite } from '../../api/api';
import { t, type MessageKey } from '../../i18n/i18n';
import { scrollElementIntoView } from '../../utils/scroll';
import {
  cloneStagesForInsertion,
  EDGE_WHEN_OPTIONS,
  graphEdges,
  isTerminalEdgeWhen,
  layoutGraph,
  reconcileLayout,
  removeDependency,
  setDependencyWhen,
  stageBadges,
  stageSummary,
  validateGraph,
  type GraphNode,
  type GraphPoint,
} from './graphModel';
import { PipelineGraphCanvas, type CanvasNode } from './PipelineGraphCanvas';

export type EditorTemplateOption = {
  id: string;
  name: string;
};

export const PipelineGraphEditor = memo(function PipelineGraphEditor(props: {
  stages: PipelineStageWrite[];
  onChange: (stages: PipelineStageWrite[]) => void;
  onInspect: (stageKey: string | null) => void;
  templates?: EditorTemplateOption[];
  onLoadTemplateStages?: (templateId: string) => Promise<PipelineStageWrite[]>;
  /** The editor's undo/redo, surfaced beside the graph: deleting a node is one keypress away, and the
   *  undo lived in a toolbar above the graph where it was easy to miss. */
  onUndo?: () => void;
  onRedo?: () => void;
  canUndo?: boolean;
  canRedo?: boolean;
}) {
  const [nodes, setNodes] = useState<GraphNode[]>(() => layoutGraph(props.stages));
  const [selectedIds, setSelectedIds] = useState<string[]>([]);
  const [selectedEdgeId, setSelectedEdgeId] = useState<string | null>(null);
  const [clipboard, setClipboard] = useState<PipelineStageWrite[]>([]);
  const [templateId, setTemplateId] = useState<string | null>(null);
  const [inserting, setInserting] = useState(false);
  const issues = useMemo(() => validateGraph(props.stages), [props.stages]);
  const edges = useMemo(() => graphEdges(props.stages), [props.stages]);
  const stageById = useMemo(
    () => new Map(props.stages.map((stage) => [stage.stageKey, stage])),
    [props.stages],
  );

  useEffect(() => {
    setNodes((current) => reconcileLayout(props.stages, current));
    setSelectedIds((current) =>
      current.filter((id) => props.stages.some((stage) => stage.stageKey === id)),
    );
  }, [props.stages]);

  const select = useCallback(
    (ids: string[]) => {
      setSelectedIds(ids);
      setSelectedEdgeId(null);
      props.onInspect(ids.length === 1 ? (ids[0] ?? null) : null);
    },
    [props.onInspect],
  );

  const selectEdge = useCallback(
    (edgeId: string | null) => {
      setSelectedEdgeId(edgeId);
      if (edgeId) {
        setSelectedIds([]);
        props.onInspect(null);
      }
    },
    [props.onInspect],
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
  }, [clipboard, props.onChange, props.onInspect, props.stages]);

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
  }, [props.onChange, props.stages, select, selectedIds]);

  const insertTemplate = useCallback(async () => {
    if (!templateId || !props.onLoadTemplateStages) return;
    setInserting(true);
    try {
      const templateStages = await props.onLoadTemplateStages(templateId);
      const reserved = new Set(props.stages.map((stage) => stage.stageKey));
      const inserted = cloneStagesForInsertion(templateStages, reserved);
      props.onChange([...props.stages, ...inserted]);
      select([]);
    } finally {
      setInserting(false);
    }
  }, [props.onChange, props.onLoadTemplateStages, props.stages, select, templateId]);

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
        if (selectedEdgeId) {
          const [from, to] = selectedEdgeId.split('->');
          if (from && to) {
            props.onChange(removeDependency(props.stages, from, to));
            selectEdge(null);
          }
        } else {
          remove();
        }
      }
    };
    window.addEventListener('keydown', keydown);
    return () => window.removeEventListener('keydown', keydown);
  }, [copy, paste, props.onChange, props.stages, remove, selectEdge, selectedEdgeId]);

  const canvasNodes: CanvasNode[] = useMemo(
    () =>
      nodes.map((node) => {
        const stage = stageById.get(node.id) ?? node.stage;
        return {
          id: node.id,
          x: node.x,
          y: node.y,
          title: stage.stageKey,
          subtitle: stage.kind,
          badges: stageBadges(stage),
          tooltip: `${stage.stageKey} · ${stage.kind}${
            stageSummary(stage) ? ` · ${stageSummary(stage)}` : ''
          }`,
        };
      }),
    [nodes, stageById],
  );

  const selectedEdge = useMemo(
    () => (selectedEdgeId ? (edges.find((edge) => edge.id === selectedEdgeId) ?? null) : null),
    [edges, selectedEdgeId],
  );
  const canvasEdges = useMemo(
    () =>
      edges.map((edge) => ({
        id: edge.id,
        from: edge.from,
        to: edge.to,
        label: edge.when ?? '',
      })),
    [edges],
  );

  const moveNodes = useCallback((positions: Record<string, GraphPoint>) => {
    setNodes((current) => current.map((node) => ({ ...node, ...(positions[node.id] ?? {}) })));
  }, []);

  const connectNodes = useCallback(
    (from: string, to: string) => {
      props.onChange(
        props.stages.map((stage) =>
          stage.stageKey === to &&
          !(stage.dependsOn ?? []).some((dependency) => dependency.stageKey === from)
            ? {
                ...stage,
                dependsOn: [...(stage.dependsOn ?? []), { stageKey: from, when: 'SUCCESS' }],
              }
            : stage,
        ),
      );
    },
    [props.onChange, props.stages],
  );

  const changeEdgeCondition = (when: string) => {
    if (!selectedEdge) return;
    props.onChange(setDependencyWhen(props.stages, selectedEdge.from, selectedEdge.to, when));
  };

  const deleteSelectedEdge = () => {
    if (!selectedEdge) return;
    props.onChange(removeDependency(props.stages, selectedEdge.from, selectedEdge.to));
    selectEdge(null);
  };

  return (
    <div className="pipeline-workbench">
      <div className="pipeline-workbench-toolbar">
        <Space wrap>
          <Button onClick={() => setNodes(layoutGraph(props.stages))}>
            {t('pipelines.graph.autoLayout')}
          </Button>
          <Button icon={<UndoOutlined />} disabled={!props.canUndo} onClick={props.onUndo}>
            {t('common.undo')}
          </Button>
          <Button icon={<RedoOutlined />} disabled={!props.canRedo} onClick={props.onRedo}>
            {t('common.redo')}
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
          {props.templates?.length ? (
            <>
              <Select
                style={{ minWidth: 180 }}
                placeholder={t('pipelines.graph.templatePlaceholder')}
                value={templateId}
                onChange={(value: string) => setTemplateId(value)}
                options={props.templates.map((template) => ({
                  value: template.id,
                  label: template.name,
                }))}
              />
              <Button
                disabled={!templateId}
                loading={inserting}
                onClick={() => void insertTemplate()}
              >
                {t('pipelines.graph.insertTemplate')}
              </Button>
            </>
          ) : null}
        </Space>
      </div>
      <div className="pipeline-workbench-grid">
        <PipelineGraphCanvas
          nodes={canvasNodes}
          edges={canvasEdges}
          selectedIds={selectedIds}
          onSelect={select}
          selectedEdgeId={selectedEdgeId}
          onEdgeSelect={selectEdge}
          onMove={moveNodes}
          onConnect={connectNodes}
          label={t('pipelines.graph.title')}
        />
        {selectedEdge ? (
          <div className="pipeline-edge-panel">
            <Typography.Text strong>
              {t('pipelines.graph.edgeCondition')}: {selectedEdge.from} → {selectedEdge.to}
            </Typography.Text>
            <Space wrap>
              <Select
                style={{ minWidth: 150 }}
                value={isTerminalEdgeWhen(selectedEdge.when) ? (selectedEdge.when ?? null) : null}
                placeholder={t('pipelines.graph.edgeCustom')}
                onChange={(value: string) => changeEdgeCondition(value)}
                options={EDGE_WHEN_OPTIONS.map((option) => ({
                  value: option,
                  label: t(`pipelines.graph.when.${option}` as MessageKey),
                }))}
              />
              {!isTerminalEdgeWhen(selectedEdge.when) ? (
                <Input
                  style={{ width: 240 }}
                  value={selectedEdge.when ?? ''}
                  onChange={(event) => changeEdgeCondition(event.target.value)}
                  placeholder="${upstream.outputs.ok}"
                />
              ) : null}
              <Button danger icon={<DeleteOutlined />} onClick={deleteSelectedEdge}>
                {t('pipelines.graph.edgeDelete')}
              </Button>
            </Space>
          </div>
        ) : null}
        <div className="pipeline-validation" aria-live="polite">
          <strong>{t('pipelines.graph.validation')}</strong>
          {issues.length === 0 ? (
            <Typography.Text type="success">{t('pipelines.graph.valid')}</Typography.Text>
          ) : null}
          {issues.map((issue) => {
            const key = `${issue.level}:${issue.stageKey ?? ''}:${issue.message}`;
            if (issue.stageKey !== undefined) {
              // Every validation answer has a non-pointer way to reach the fix: the message itself
              // selects the offending stage so its card and dependency form come into view.
              return (
                <Button
                  key={key}
                  type="link"
                  danger={issue.level === 'error'}
                  onClick={() => {
                    const stageKey = issue.stageKey as string;
                    select([stageKey]);
                    // Selection expands the stage card below the graph. Wait one frame for that render,
                    // then move keyboard focus to its stage-key field instead of only scrolling it into
                    // view and leaving the operator in the validation list.
                    requestAnimationFrame(() => {
                      const card = document.querySelector<HTMLElement>(
                        `[data-stage-editor-key="${CSS.escape(stageKey)}"]`,
                      );
                      scrollElementIntoView(card, { block: 'center', behavior: 'smooth' });
                      card
                        ?.querySelector<HTMLElement>('input[aria-label]')
                        ?.focus({ preventScroll: true });
                    });
                  }}
                >
                  {t(issue.message, issue.params)}
                </Button>
              );
            }
            return (
              <Alert
                key={key}
                type={issue.level === 'error' ? 'error' : 'warning'}
                showIcon
                title={t(issue.message, issue.params)}
              />
            );
          })}
        </div>
      </div>
    </div>
  );
});
