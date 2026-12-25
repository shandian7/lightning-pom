// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { describe, expect, it } from 'vitest';
import { clampZoom, minimapBounds, nodesInSelectionBox, panScale, selectionRect } from './geometry';
import type { CanvasNode } from './types';

function node(id: string, x: number, y: number): CanvasNode {
  return { id, title: id, x, y };
}

describe('graph canvas geometry', () => {
  it('clamps zoom to the supported range', () => {
    expect(clampZoom(0.1)).toBe(0.35);
    expect(clampZoom(1)).toBe(1);
    expect(clampZoom(4)).toBe(2);
  });

  it('converts a screen-pixel pan distance into graph units', () => {
    expect(panScale(960, 1)).toBe(1);
    expect(panScale(480, 2)).toBe(1);
    expect(panScale(0, 1)).toBe(1);
  });

  it('normalizes a reversed selection rectangle', () => {
    expect(selectionRect({ start: { x: 40, y: 50 }, current: { x: 10, y: 20 } })).toEqual({
      x: 10,
      y: 20,
      width: 30,
      height: 30,
    });
  });

  it('selects nodes intersecting the box and preserves node order', () => {
    const nodes = [node('a', 0, 0), node('b', 400, 0), node('c', 0, 300)];
    const box = { start: { x: 10, y: 10 }, current: { x: 210, y: 160 } };
    expect(nodesInSelectionBox(nodes, (item) => item, box)).toEqual(['a']);
  });

  it('uses dragged positions for minimap bounds and keeps the canvas floor', () => {
    const nodes = [node('a', 100, 120)];
    expect(minimapBounds(nodes, {})).toEqual({ maxX: 960, maxY: 520 });
    expect(minimapBounds(nodes, { a: { x: 900, y: 700 } })).toEqual({
      maxX: 1084,
      maxY: 764,
    });
  });
});
