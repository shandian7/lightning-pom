// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { memo } from 'react';
import { t } from '../../../i18n/i18n';
import { GRAPH_NODE_HEIGHT, GRAPH_NODE_WIDTH } from '../graphModel';
import { CANVAS_HEIGHT, CANVAS_WIDTH, type CanvasNode } from './types';

export const MINIMAP_WIDTH = 180;
export const MINIMAP_HEIGHT = 96;

export const GraphMinimap = memo(function GraphMinimap(props: {
  nodes: CanvasNode[];
  selected: Set<string>;
  previewNodes: Map<string, CanvasNode>;
  miniScale: number;
  pan: { x: number; y: number };
  zoom: number;
}) {
  return (
    <svg
      className="pipeline-graph-minimap"
      width={MINIMAP_WIDTH}
      height={MINIMAP_HEIGHT}
      viewBox={`0 0 ${MINIMAP_WIDTH} ${MINIMAP_HEIGHT}`}
      role="img"
      aria-label={t('pipelines.graph.minimap')}
    >
      <rect width={MINIMAP_WIDTH} height={MINIMAP_HEIGHT} fill="var(--lp-panel-2)" />
      {props.nodes.map((base) => {
        const node = props.previewNodes.get(base.id) ?? base;
        return (
          <rect
            key={node.id}
            x={node.x * props.miniScale}
            y={node.y * props.miniScale}
            width={GRAPH_NODE_WIDTH * props.miniScale}
            height={GRAPH_NODE_HEIGHT * props.miniScale}
            fill={props.selected.has(node.id) ? 'var(--lp-accent)' : 'var(--lp-line-strong)'}
          />
        );
      })}
      <rect
        x={-props.pan.x * props.zoom * props.miniScale}
        y={-props.pan.y * props.zoom * props.miniScale}
        width={CANVAS_WIDTH * props.miniScale}
        height={CANVAS_HEIGHT * props.miniScale}
        fill="none"
        stroke="var(--lp-accent)"
      />
    </svg>
  );
});
