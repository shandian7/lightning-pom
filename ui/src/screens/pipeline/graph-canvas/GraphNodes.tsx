// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { memo, type PointerEvent as ReactPointerEvent } from 'react';
import { t, type MessageKey } from '../../../i18n/i18n';
import { GRAPH_NODE_HEIGHT, GRAPH_NODE_WIDTH } from '../graphModel';
import type { CanvasNode } from './types';

const BADGE_LETTERS: Record<string, string> = {
  MATRIX: 'M',
  FOR_EACH: 'E',
  WHILE: 'W',
  SUB: 'S',
  APPROVAL: 'A',
  RETRY: 'R',
  JOIN_ANY: 'J',
  JOIN_QUORUM: 'Q',
  LOCK: 'L',
  CONDITION: 'C',
  INSTANCES: 'N',
};

function badgeLetter(badge: string): string {
  return BADGE_LETTERS[badge] ?? badge.slice(0, 1).toUpperCase();
}

function badgeTitle(badge: string): string {
  return t(`pipelines.graph.badge.${badge}` as MessageKey);
}

export const GraphNodes = memo(function GraphNodes(props: {
  nodes: CanvasNode[];
  selected: Set<string>;
  critical: Set<string>;
  readOnly?: boolean | undefined;
  connectFrom: string | null;
  onNodePointerDown: (event: ReactPointerEvent<SVGGElement>, id: string) => void;
  onSelect: (id: string, additive: boolean) => void;
  onConnectStart: (id: string) => void;
  onConnect: (from: string, to: string) => void;
}) {
  return (
    <>
      {props.nodes.map((node) => {
        const selected = props.selected.has(node.id);
        return (
          // biome-ignore lint/a11y/useSemanticElements: SVG graph nodes cannot be HTML buttons.
          <g
            key={node.id}
            className={`pipeline-graph-node ${selected ? 'is-selected' : ''} ${props.critical.has(node.id) ? 'is-critical' : ''}`}
            transform={`translate(${node.x} ${node.y})`}
            role="button"
            tabIndex={0}
            data-node-id={node.id}
            data-status={node.status ?? ''}
            aria-pressed={selected}
            aria-label={`${node.title}${node.subtitle ? `, ${node.subtitle}` : ''}`}
            onPointerDown={(event) => props.onNodePointerDown(event, node.id)}
            onKeyDown={(event) => {
              if (event.key === 'Enter' || event.key === ' ') {
                event.preventDefault();
                props.onSelect(node.id, event.shiftKey);
              }
            }}
          >
            <title>{node.tooltip ?? node.subtitle ?? node.title}</title>
            <rect
              width={GRAPH_NODE_WIDTH}
              height={GRAPH_NODE_HEIGHT}
              rx={8}
              fill="var(--lp-card)"
              {...nodePaint(node, selected)}
            />
            {/* Focus and critical-path are their own channels, drawn beside the status stroke instead of
                over it: hover or keyboard focus must never repaint a failed node as healthy mint. */}
            <rect
              className="pipeline-graph-node-focus-ring"
              x={-3}
              y={-3}
              width={GRAPH_NODE_WIDTH + 6}
              height={GRAPH_NODE_HEIGHT + 6}
              rx={10}
              fill="none"
              pointerEvents="none"
            />
            {props.critical.has(node.id) ? (
              <rect
                className="pipeline-graph-node-critical-ring"
                width={GRAPH_NODE_WIDTH}
                height={GRAPH_NODE_HEIGHT}
                rx={8}
                fill="none"
                pointerEvents="none"
              />
            ) : null}
            {node.blocked ? (
              <circle cx={16} cy={9} r={4} fill="var(--lp-warning)" data-graph-blocked />
            ) : null}
            {(node.badges ?? []).slice(0, 3).map((badge, badgeIndex) => (
              <g key={badge} transform={`translate(${GRAPH_NODE_WIDTH - 16 - badgeIndex * 20} 9)`}>
                <circle r={8} fill="var(--lp-panel-2)" stroke="var(--lp-line-strong)" />
                <text
                  textAnchor="middle"
                  y={3}
                  fontSize={10}
                  fontWeight={600}
                  fill="var(--lp-ink-2)"
                  pointerEvents="none"
                >
                  {badgeLetter(badge)}
                </text>
                <title>{badgeTitle(badge)}</title>
              </g>
            ))}
            <text
              x={12}
              y={25}
              fill="var(--lp-ink)"
              fontSize={13}
              fontWeight={600}
              pointerEvents="none"
            >
              {node.title}
            </text>
            <text x={12} y={45} fill="var(--lp-ink-3)" fontSize={11} pointerEvents="none">
              {node.subtitle ?? node.status ?? ''}
            </text>
            {!props.readOnly ? (
              <>
                <circle
                  cx={0}
                  cy={GRAPH_NODE_HEIGHT / 2}
                  r={5}
                  fill="var(--lp-panel)"
                  stroke="var(--lp-accent)"
                  strokeWidth={2}
                  cursor="crosshair"
                  data-graph-port
                  onPointerDown={(event) => {
                    event.stopPropagation();
                    if (props.connectFrom) {
                      props.onConnect(props.connectFrom, node.id);
                    }
                  }}
                />
                <circle
                  cx={GRAPH_NODE_WIDTH}
                  cy={GRAPH_NODE_HEIGHT / 2}
                  r={5}
                  fill="var(--lp-panel)"
                  stroke="var(--lp-accent)"
                  strokeWidth={2}
                  cursor="crosshair"
                  data-graph-port
                  onPointerDown={(event) => {
                    event.stopPropagation();
                    props.onConnectStart(node.id);
                  }}
                />
              </>
            ) : null}
          </g>
        );
      })}
    </>
  );
});

function nodePaint(node: CanvasNode, selected: boolean) {
  const failed = node.status === 'FAILED' || node.status === 'ABNORMAL';
  const waiting = node.status === 'WAITING_APPROVAL' || node.status === 'QUEUED';
  const active = node.status === 'RUNNING' || node.status === 'SUCCEEDED';
  // Critical alone does not tint the node solid - it wears the dashed ring above - so "on the critical
  // path" never masquerades as "running". Only selection and the live states own the stroke colour.
  const emphasized = selected || failed || active;
  return {
    stroke: failed
      ? 'var(--lp-danger)'
      : waiting
        ? 'var(--lp-warning)'
        : emphasized
          ? 'var(--lp-accent)'
          : 'var(--lp-line-strong)',
    strokeWidth: emphasized ? 2 : 1,
  };
}
