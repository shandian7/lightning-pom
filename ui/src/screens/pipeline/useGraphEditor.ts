// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useMemo, useState } from 'react';
import type { PipelineStageWrite } from '../../api/api';
import {
  cloneStagesForInsertion,
  graphEdges,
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
import type { CanvasNode } from './PipelineGraphCanvas';

/** The pipeline graph editor's layout, selection, clipboard, template insertion and keyboard shortcuts. */
export function useGraphEditor(props: {
  stages: PipelineStageWrite[];
  onChange: (stages: PipelineStageWrite[]) => void;
  onInspect: (stageKey: string | null) => void;
  onLoadTemplateStages?: ((templateId: string) => Promise<PipelineStageWrite[]>) | undefined;
}) {
  const { stages, onChange, onInspect, onLoadTemplateStages } = props;
  const [nodes, setNodes] = useState<GraphNode[]>(() => layoutGraph(stages));
  const [selectedIds, setSelectedIds] = useState<string[]>([]);
  const [selectedEdgeId, setSelectedEdgeId] = useState<string | null>(null);
  const [clipboard, setClipboard] = useState<PipelineStageWrite[]>([]);
  const [templateId, setTemplateId] = useState<string | null>(null);
  const [inserting, setInserting] = useState(false);
  const issues = useMemo(() => validateGraph(stages), [stages]);
  const edges = useMemo(() => graphEdges(stages), [stages]);
  const stageById = useMemo(
    () => new Map(stages.map((stage) => [stage.stageKey, stage])),
    [stages],
  );

  useEffect(() => {
    setNodes((current) => reconcileLayout(stages, current));
    setSelectedIds((current) =>
      current.filter((id) => stages.some((stage) => stage.stageKey === id)),
    );
  }, [stages]);

  const select = useCallback(
    (ids: string[]) => {
      setSelectedIds(ids);
      setSelectedEdgeId(null);
      onInspect(ids.length === 1 ? (ids[0] ?? null) : null);
    },
    [onInspect],
  );

  const selectEdge = useCallback(
    (edgeId: string | null) => {
      setSelectedEdgeId(edgeId);
      if (edgeId) {
        setSelectedIds([]);
        onInspect(null);
      }
    },
    [onInspect],
  );

  const copy = useCallback(() => {
    const keys = new Set(selectedIds);
    setClipboard(structuredClone(stages.filter((stage) => keys.has(stage.stageKey))));
  }, [stages, selectedIds]);

  const paste = useCallback(() => {
    if (clipboard.length === 0) return;
    const reserved = new Set(stages.map((stage) => stage.stageKey));
    const inserted = cloneStagesForInsertion(clipboard, reserved);
    onChange([...stages, ...inserted]);
    setSelectedIds(inserted.map((stage) => stage.stageKey));
    onInspect(inserted.length === 1 ? (inserted[0]?.stageKey ?? null) : null);
  }, [clipboard, onChange, onInspect, stages]);

  const remove = useCallback(() => {
    const keys = new Set(selectedIds);
    if (keys.size === 0) return;
    onChange(
      stages
        .filter((stage) => !keys.has(stage.stageKey))
        .map((stage) => ({
          ...stage,
          dependsOn: (stage.dependsOn ?? []).filter((dependency) => !keys.has(dependency.stageKey)),
        })),
    );
    select([]);
  }, [onChange, stages, select, selectedIds]);

  const insertTemplate = useCallback(async () => {
    if (!templateId || !onLoadTemplateStages) return;
    setInserting(true);
    try {
      const templateStages = await onLoadTemplateStages(templateId);
      const reserved = new Set(stages.map((stage) => stage.stageKey));
      const inserted = cloneStagesForInsertion(templateStages, reserved);
      onChange([...stages, ...inserted]);
      select([]);
    } finally {
      setInserting(false);
    }
  }, [onChange, onLoadTemplateStages, stages, select, templateId]);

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
            onChange(removeDependency(stages, from, to));
            selectEdge(null);
          }
        } else {
          remove();
        }
      }
    };
    window.addEventListener('keydown', keydown);
    return () => window.removeEventListener('keydown', keydown);
  }, [copy, paste, onChange, stages, remove, selectEdge, selectedEdgeId]);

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
      onChange(
        stages.map((stage) =>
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
    [onChange, stages],
  );

  const changeEdgeCondition = (when: string) => {
    if (!selectedEdge) return;
    onChange(setDependencyWhen(stages, selectedEdge.from, selectedEdge.to, when));
  };

  const deleteSelectedEdge = () => {
    if (!selectedEdge) return;
    onChange(removeDependency(stages, selectedEdge.from, selectedEdge.to));
    selectEdge(null);
  };

  const autoLayout = useCallback(() => setNodes(layoutGraph(stages)), [stages]);

  return {
    selectedIds,
    selectedEdgeId,
    clipboard,
    templateId,
    setTemplateId,
    inserting,
    issues,
    canvasNodes,
    canvasEdges,
    selectedEdge,
    select,
    selectEdge,
    copy,
    paste,
    remove,
    insertTemplate,
    moveNodes,
    connectNodes,
    changeEdgeCondition,
    deleteSelectedEdge,
    autoLayout,
  };
}

export type GraphEditorModel = ReturnType<typeof useGraphEditor>;
