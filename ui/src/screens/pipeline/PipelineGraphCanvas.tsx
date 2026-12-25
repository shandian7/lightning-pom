// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { MinusOutlined, PlusOutlined } from '@ant-design/icons';
import { Button, Space, Tooltip } from 'antd';
import { memo, useMemo } from 'react';
import { t } from '../../i18n/i18n';
import type { GraphPoint } from './graphModel';
import { GraphEdges } from './graph-canvas/GraphEdges';
import { GraphMinimap, MINIMAP_HEIGHT, MINIMAP_WIDTH } from './graph-canvas/GraphMinimap';
import { GraphNodes } from './graph-canvas/GraphNodes';
import { minimapBounds, selectionRect } from './graph-canvas/geometry';
import {
  CANVAS_HEIGHT,
  CANVAS_WIDTH,
  type CanvasEdge,
  type CanvasNode,
} from './graph-canvas/types';
import { useGraphGestures } from './graph-canvas/useGraphGestures';

export type { CanvasEdge, CanvasNode } from './graph-canvas/types';

export const PipelineGraphCanvas = memo(function PipelineGraphCanvas(props: {
  nodes: CanvasNode[];
  edges: CanvasEdge[];
  selectedIds?: string[];
  onSelect?: (ids: string[]) => void;
  onMove?: (positions: Record<string, GraphPoint>) => void;
  onConnect?: (from: string, to: string) => void;
  onEdgeSelect?: (edgeId: string | null) => void;
  selectedEdgeId?: string | null;
  readOnly?: boolean;
  criticalPathIds?: string[];
  label?: string;
}) {
  const selected = useMemo(() => new Set(props.selectedIds ?? []), [props.selectedIds]);
  const critical = useMemo(() => new Set(props.criticalPathIds ?? []), [props.criticalPathIds]);
  const gestures = useGraphGestures({
    nodes: props.nodes,
    selected,
    readOnly: props.readOnly,
    onSelect: props.onSelect,
    onMove: props.onMove,
    onConnect: props.onConnect,
  });
  const bounds = useMemo(
    () => minimapBounds(props.nodes, gestures.preview),
    [props.nodes, gestures.preview],
  );
  const miniScale = Math.min(MINIMAP_WIDTH / bounds.maxX, MINIMAP_HEIGHT / bounds.maxY);
  const selection = gestures.selectionBox ? selectionRect(gestures.selectionBox) : null;

  return (
    <div className="pipeline-graph-canvas">
      <div className="pipeline-graph-toolbar">
        <Space>
          <Tooltip title={t('pipelines.graph.zoomOut')}>
            <Button size="small" icon={<MinusOutlined />} onClick={() => gestures.zoomBy(-0.15)} />
          </Tooltip>
          <span className="pipeline-graph-zoom">{Math.round(gestures.zoom * 100)}%</span>
          <Tooltip title={t('pipelines.graph.zoomIn')}>
            <Button size="small" icon={<PlusOutlined />} onClick={() => gestures.zoomBy(0.15)} />
          </Tooltip>
          <Button size="small" onClick={gestures.resetView}>
            {t('pipelines.graph.reset')}
          </Button>
        </Space>
        {!props.readOnly ? (
          <span className="pipeline-graph-hint">{t('pipelines.graph.hint')}</span>
        ) : null}
      </div>
      {/* biome-ignore lint/a11y/useSemanticElements: an SVG grouping containing node buttons cannot be an HTML fieldset. */}
      <svg
        ref={gestures.svgRef}
        className="pipeline-graph-svg"
        viewBox={`${gestures.pan.x} ${gestures.pan.y} ${CANVAS_WIDTH / gestures.zoom} ${CANVAS_HEIGHT / gestures.zoom}`}
        role="group"
        aria-label={props.label ?? t('pipelines.graph.canvasLabel')}
        onPointerDown={gestures.beginBackground}
        onPointerMove={gestures.move}
        onPointerUp={gestures.end}
        onPointerCancel={gestures.end}
      >
        <defs>
          <marker
            id="pipeline-arrow"
            markerWidth="8"
            markerHeight="8"
            refX="7"
            refY="4"
            orient="auto"
          >
            <path d="M0,0 L8,4 L0,8 z" fill="var(--lp-line-strong)" />
          </marker>
          <pattern id="pipeline-dots" width="20" height="20" patternUnits="userSpaceOnUse">
            <circle cx="1" cy="1" r="1" fill="var(--lp-line)" />
          </pattern>
        </defs>
        <rect x={-5000} y={-5000} width={10000} height={10000} fill="url(#pipeline-dots)" />
        <GraphEdges
          edges={props.edges}
          displayNode={gestures.displayNode}
          selectedEdgeId={props.selectedEdgeId}
          critical={critical}
          onEdgeSelect={props.onEdgeSelect}
        />
        <GraphNodes
          nodes={gestures.visibleNodes}
          selected={selected}
          critical={critical}
          readOnly={props.readOnly}
          connectFrom={gestures.connectFrom}
          onNodePointerDown={gestures.beginNodeDrag}
          onSelect={gestures.selectNode}
          onConnectStart={gestures.startConnect}
          onConnect={gestures.completeConnect}
        />
        {selection ? (
          <rect
            x={selection.x}
            y={selection.y}
            width={selection.width}
            height={selection.height}
            fill="var(--lp-accent-soft-strong)"
            stroke="var(--lp-accent)"
            strokeDasharray="4 3"
          />
        ) : null}
      </svg>
      <GraphMinimap
        nodes={props.nodes}
        selected={selected}
        previewNodes={gestures.previewNodes}
        miniScale={miniScale}
        pan={gestures.pan}
        zoom={gestures.zoom}
      />
      {gestures.connectFrom ? (
        <div className="pipeline-graph-connect" role="status">
          {t('pipelines.graph.connectTarget')}
        </div>
      ) : null}
    </div>
  );
});
