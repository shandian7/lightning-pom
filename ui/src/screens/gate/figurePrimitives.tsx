// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { boxEdges, boxOutline, iso, roundPolygon, wallMatrix } from './iso';
import type { Box, Point } from './iso';

/** The corner radius every drawn object carries, in scene units. */
export const CORNER = 3;

/** The drawing is authored around each figure's own origin; the scene transform carries it into place. */
export const LOCAL: Point = { x: 0, y: 0 };

/** The rounded silhouette of a box, the way a drawn object is outlined. */
export function silhouette(box: Box, radius: number = CORNER): string {
  return roundPolygon(boxOutline(box, LOCAL), radius);
}

/** The three edges a box's visible faces meet on. */
export function faceEdges(box: Box): string {
  return boxEdges(box, LOCAL).internal;
}

/** The wall a shape stands on: the transform that draws it flat against the left-front plane. */
export function wallTransform(depth: number, top: number): string {
  const anchor = iso(0, depth, top);
  return `translate(${anchor.x} ${anchor.y}) ${wallMatrix()}`;
}

export function HitArea(props: {
  bounds: { x: number; y: number; width: number; height: number };
}) {
  return (
    <rect
      className="lp-gate-hit"
      x={props.bounds.x}
      y={props.bounds.y}
      width={props.bounds.width}
      height={props.bounds.height}
    />
  );
}
