// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { GraphPoint } from '../graphModel';

/** The first two active touch points, or null while fewer than two fingers are down. */
export function twoTouches(touches: Map<number, GraphPoint>): [GraphPoint, GraphPoint] | null {
  const [first, second] = [...touches.values()];
  return first !== undefined && second !== undefined ? [first, second] : null;
}

/** Distance between two fingers, floored at 1 so a pinch never divides by zero. */
export function pinchDistance(first: GraphPoint, second: GraphPoint): number {
  return Math.max(1, Math.hypot(first.x - second.x, first.y - second.y));
}

/** Midpoint between two fingers. */
export function pinchMidpoint(first: GraphPoint, second: GraphPoint): GraphPoint {
  return { x: (first.x + second.x) / 2, y: (first.y + second.y) / 2 };
}

/** New pan origin for a background pan from `start` to `current` at the given canvas scale. */
export function pannedOrigin(
  origin: GraphPoint,
  start: GraphPoint,
  current: GraphPoint,
  scale: number,
): GraphPoint {
  return {
    x: origin.x - (current.x - start.x) * scale,
    y: origin.y - (current.y - start.y) * scale,
  };
}

/** New preview positions for every dragged node, floored at the canvas origin. */
export function draggedPositions(
  origins: Map<string, GraphPoint>,
  dx: number,
  dy: number,
): Map<string, GraphPoint> {
  const positions = new Map<string, GraphPoint>();
  for (const [id, origin] of origins) {
    positions.set(id, { x: Math.max(0, origin.x + dx), y: Math.max(0, origin.y + dy) });
  }
  return positions;
}

/** The geometry a node drag started with: pointer origin, original positions and live preview. */
export type DragState = {
  start: GraphPoint;
  origins: Map<string, GraphPoint>;
  positions: Map<string, GraphPoint>;
};

/** The geometry a background pan started with. */
export type PanState = {
  start: GraphPoint;
  origin: GraphPoint;
};

/** The geometry a two-finger pinch started with. */
export type PinchState = {
  distance: number;
  zoom: number;
  mid: GraphPoint;
  pan: GraphPoint;
};

/** Captures the starting geometry of a two-finger pinch from the two active touch points. */
export function startPinch(
  pair: [GraphPoint, GraphPoint],
  zoom: number,
  pan: GraphPoint,
): PinchState {
  return {
    distance: pinchDistance(...pair),
    zoom,
    mid: pinchMidpoint(...pair),
    pan,
  };
}

/** Selection after clicking a node: replace, or toggle it with additive (Shift) click semantics. */
export function selectionForClick(selected: Set<string>, id: string, additive: boolean): string[] {
  if (!additive) return [id];
  return selected.has(id) ? [...selected].filter((key) => key !== id) : [...selected, id];
}

/** The ids a drag start applies to: Shift adds the node, a selected node keeps the group, otherwise just it. */
export function dragSelection(selected: Set<string>, id: string, additive: boolean): string[] {
  if (additive) return [...new Set([...selected, id])];
  return selected.has(id) ? [...selected] : [id];
}
