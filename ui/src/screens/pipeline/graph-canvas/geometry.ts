// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { GRAPH_NODE_HEIGHT, GRAPH_NODE_WIDTH, type GraphPoint } from '../graphModel';
import { CANVAS_HEIGHT, CANVAS_WIDTH, type CanvasNode } from './types';

export const MIN_ZOOM = 0.35;
export const MAX_ZOOM = 2;

export type BoxState = {
  start: GraphPoint;
  current: GraphPoint;
};

export function clampZoom(value: number): number {
  return Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, value));
}

/** Convert a client pointer position into the SVG's current pan/zoom coordinate space. */
export function toGraphPoint(
  svg: SVGSVGElement | null,
  clientX: number,
  clientY: number,
): GraphPoint {
  if (!svg || typeof svg.getScreenCTM !== 'function') return { x: 0, y: 0 };
  const matrix = svg.getScreenCTM();
  if (!matrix) return { x: 0, y: 0 };
  const point = svg.createSVGPoint();
  point.x = clientX;
  point.y = clientY;
  const transformed = point.matrixTransform(matrix.inverse());
  return { x: transformed.x, y: transformed.y };
}

/** A screen pixel expressed in graph units at the current zoom and actual SVG width. */
export function panScale(svgWidth: number, zoom: number): number {
  return CANVAS_WIDTH / zoom / (svgWidth || CANVAS_WIDTH);
}

export function selectionRect(box: BoxState) {
  return {
    x: Math.min(box.start.x, box.current.x),
    y: Math.min(box.start.y, box.current.y),
    width: Math.abs(box.current.x - box.start.x),
    height: Math.abs(box.current.y - box.start.y),
  };
}

export function nodesInSelectionBox(
  nodes: CanvasNode[],
  positionOf: (node: CanvasNode) => GraphPoint,
  box: BoxState,
): string[] {
  const x = Math.min(box.start.x, box.current.x);
  const y = Math.min(box.start.y, box.current.y);
  const right = Math.max(box.start.x, box.current.x);
  const bottom = Math.max(box.start.y, box.current.y);
  return nodes
    .filter((node) => {
      const position = positionOf(node);
      return (
        position.x < right &&
        position.x + GRAPH_NODE_WIDTH > x &&
        position.y < bottom &&
        position.y + GRAPH_NODE_HEIGHT > y
      );
    })
    .map((node) => node.id);
}

export function minimapBounds(
  nodes: CanvasNode[],
  preview: Record<string, GraphPoint>,
): { maxX: number; maxY: number } {
  return nodes.reduce(
    (acc, node) => {
      const position = preview[node.id] ?? node;
      return {
        maxX: Math.max(acc.maxX, position.x + GRAPH_NODE_WIDTH),
        maxY: Math.max(acc.maxY, position.y + GRAPH_NODE_HEIGHT),
      };
    },
    { maxX: CANVAS_WIDTH, maxY: CANVAS_HEIGHT },
  );
}
