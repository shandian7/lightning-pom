// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { memo } from 'react';
import { GRAPH_NODE_HEIGHT, GRAPH_NODE_WIDTH } from '../graphModel';
import type { CanvasEdge, CanvasNode } from './types';

export const GraphEdges = memo(function GraphEdges(props: {
  edges: CanvasEdge[];
  displayNode: (id: string) => CanvasNode | undefined;
  selectedEdgeId?: string | null | undefined;
  critical: Set<string>;
  onEdgeSelect?: ((id: string) => void) | undefined;
}) {
  const editable = props.onEdgeSelect !== undefined;
  return (
    <>
      {props.edges.map((edge) => {
        const from = props.displayNode(edge.from);
        const to = props.displayNode(edge.to);
        // The critical path has its own channel - a dashed mint line - distinct from the solid mint a
        // click selection paints, so "on the path" and "the thing I just selected" never share a look.
        const onPath =
          props.critical.has(edge.from) && props.critical.has(edge.to) ? 'var(--lp-accent)' : null;
        const isSelected = props.selectedEdgeId === edge.id;
        const stroke = isSelected ? 'var(--lp-accent)' : (onPath ?? 'var(--lp-line-strong)');
        const waiting = edge.state === 'WAITING';
        const dash = waiting ? '6 4' : onPath ? '8 4' : undefined;
        const path = edgePath(from, to);
        return (
          <g key={edge.id} aria-hidden={editable ? undefined : true}>
            {/* The visible edge is a thin stroke; a 12-unit transparent hit path carries pointer and
                keyboard so selecting an edge does not demand sub-pixel aim. */}
            {editable ? (
              // biome-ignore lint/a11y/useSemanticElements: SVG graph edges cannot be HTML buttons.
              <path
                d={path}
                fill="none"
                stroke="transparent"
                strokeWidth={12}
                className="pipeline-graph-edge-hit"
                role="button"
                tabIndex={0}
                aria-pressed={isSelected}
                aria-label={`${edge.from}->${edge.to}${edge.label ? ` ${edge.label}` : ''}`}
                style={{ cursor: 'pointer' }}
                onPointerDown={(event) => {
                  event.stopPropagation();
                  props.onEdgeSelect?.(edge.id);
                }}
                onKeyDown={(event) => {
                  if (event.key === 'Enter' || event.key === ' ') {
                    event.preventDefault();
                    props.onEdgeSelect?.(edge.id);
                  }
                }}
              />
            ) : null}
            <path
              d={path}
              fill="none"
              stroke={stroke}
              strokeWidth={isSelected || onPath ? 2.5 : 1.5}
              strokeDasharray={dash}
              markerEnd="url(#pipeline-arrow)"
              pointerEvents="none"
            />
            {edge.label ? <EdgeLabel edge={edge} from={from} to={to} /> : null}
          </g>
        );
      })}
    </>
  );
});

function EdgeLabel(props: {
  edge: CanvasEdge;
  from: CanvasNode | undefined;
  to: CanvasNode | undefined;
}) {
  const startX = (props.from?.x ?? 0) + GRAPH_NODE_WIDTH;
  const startY = (props.from?.y ?? 0) + GRAPH_NODE_HEIGHT / 2;
  const endX = props.to?.x ?? 0;
  const endY = (props.to?.y ?? 0) + GRAPH_NODE_HEIGHT / 2;
  return (
    <>
      <rect
        x={(startX + endX) / 2 - 34}
        y={(startY + endY) / 2 - 9}
        width={68}
        height={16}
        rx={8}
        fill="var(--lp-panel)"
        stroke="var(--lp-line)"
        pointerEvents="none"
      />
      <text
        x={(startX + endX) / 2}
        y={(startY + endY) / 2 + 3}
        textAnchor="middle"
        fontSize={11}
        fill="var(--lp-ink-2)"
        pointerEvents="none"
      >
        {props.edge.label}
      </text>
    </>
  );
}

export function edgePath(from: CanvasNode | undefined, to: CanvasNode | undefined): string {
  if (!from || !to) return '';
  const startX = from.x + GRAPH_NODE_WIDTH;
  const startY = from.y + GRAPH_NODE_HEIGHT / 2;
  const endX = to.x;
  const endY = to.y + GRAPH_NODE_HEIGHT / 2;
  const bend = Math.max(36, Math.abs(endX - startX) / 2);
  return `M ${startX} ${startY} C ${startX + bend} ${startY}, ${endX - bend} ${endY}, ${endX} ${endY}`;
}
