// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * The gate scene's one projection.
 *
 * Every shape in the sign-in figure - the blade cabinet, the control-plane deck, the console panel and
 * the background turntable - is drawn in the coordinates this module defines, and every line that joins
 * two of them starts at a point the drawing itself computed. That is the point of the module: a link
 * cannot end in mid-air, because its endpoint is a corner of the figure it leaves.
 *
 * <p>The projection is true isometric: the x and y axes run at 30 degrees to the horizontal and z is up.
 * A point of the drawing's own space (x to the right, y away from the viewer, z up) lands on the scene at
 *
 * <pre>
 *   screen.x = (x - y) * cos(30deg)
 *   screen.y = (x + y) / 2 - z
 * </pre>
 *
 * <p>Two matrices reuse the same numbers for the shapes that are better drawn as a rectangle than as a
 * polygon: {@link floorMatrix} for the ground plane and {@link wallMatrix} for the left-front elevation.
 * A rounded rectangle put through either matrix comes out as an isometric rounded rectangle, because the
 * rounding rides the transform with the rest of the shape.
 */

/** cos(30deg): how much of a unit along x or y survives on the horizontal. */
export const ISO_COS30 = Math.cos(Math.PI / 6);

export interface Point {
  x: number;
  y: number;
}

/** A box in the drawing's own space. */
export interface Box {
  x0: number;
  x1: number;
  y0: number;
  y1: number;
  z0: number;
  z1: number;
}

/** A rectangle on the scene's plane. */
export interface Bounds {
  x: number;
  y: number;
  width: number;
  height: number;
}

/** The three faces of a box the camera can see. */
export interface Faces {
  /** The lid, at z1. */
  top: string;
  /** The left-front face, at y1 - the one the blades and the console panel stand on. */
  front: string;
  /** The right-front face, at x1. */
  side: string;
}

/** Projects a point of the drawing's space onto the scene's plane. */
export function iso(x: number, y: number, z: number): Point {
  return { x: (x - y) * ISO_COS30, y: (x + y) * 0.5 - z };
}

/** Moves a projected point to where its figure stands in the scene. */
export function place(point: Point, origin: Point): Point {
  return { x: point.x + origin.x, y: point.y + origin.y };
}

/** The ground plane: a square drawn through it comes out as an isometric diamond. */
export function floorMatrix(): string {
  return `matrix(${ISO_COS30}, 0.5, ${-ISO_COS30}, 0.5, 0, 0)`;
}

/** The left-front elevation: a rectangle drawn through it comes out as the isometric face. */
export function wallMatrix(): string {
  return `matrix(${ISO_COS30}, 0.5, 0, 1, 0, 0)`;
}

/** Rounds to two decimals, so the path strings stay readable in the DOM. */
export function round(value: number): number {
  return Math.round(value * 100) / 100;
}

/** An open path through the given points. */
export function polyline(points: Point[]): string {
  return points
    .map((point, index) => `${index === 0 ? 'M' : 'L'} ${round(point.x)} ${round(point.y)}`)
    .join(' ');
}

/** A closed path through the given points. */
export function polygon(points: Point[]): string {
  return `${polyline(points)} Z`;
}

/** The three visible faces of a box, projected and placed. */
export function boxFaces(box: Box, origin: Point): Faces {
  const point = (x: number, y: number, z: number) => place(iso(x, y, z), origin);
  return {
    top: polygon([
      point(box.x0, box.y0, box.z1),
      point(box.x1, box.y0, box.z1),
      point(box.x1, box.y1, box.z1),
      point(box.x0, box.y1, box.z1),
    ]),
    front: polygon([
      point(box.x0, box.y1, box.z0),
      point(box.x1, box.y1, box.z0),
      point(box.x1, box.y1, box.z1),
      point(box.x0, box.y1, box.z1),
    ]),
    side: polygon([
      point(box.x1, box.y0, box.z0),
      point(box.x1, box.y1, box.z0),
      point(box.x1, box.y1, box.z1),
      point(box.x1, box.y0, box.z1),
    ]),
  };
}

/** The scene-space bounds of a projected box. */
export function boxBounds(box: Box, origin: Point): Bounds {
  const points: Point[] = [];
  for (const x of [box.x0, box.x1]) {
    for (const y of [box.y0, box.y1]) {
      for (const z of [box.z0, box.z1]) {
        points.push(place(iso(x, y, z), origin));
      }
    }
  }
  return boundsOf(points);
}

/** The scene-space bounds of a set of projected points. */
export function boundsOf(points: Point[]): Bounds {
  let minX = Number.POSITIVE_INFINITY;
  let minY = Number.POSITIVE_INFINITY;
  let maxX = Number.NEGATIVE_INFINITY;
  let maxY = Number.NEGATIVE_INFINITY;
  for (const point of points) {
    minX = Math.min(minX, point.x);
    minY = Math.min(minY, point.y);
    maxX = Math.max(maxX, point.x);
    maxY = Math.max(maxY, point.y);
  }
  return { x: round(minX), y: round(minY), width: round(maxX - minX), height: round(maxY - minY) };
}

/** The scene-space bounds that contain every one of the given bounds. */
export function unionBounds(bounds: Bounds[]): Bounds {
  const minX = Math.min(...bounds.map((entry) => entry.x));
  const minY = Math.min(...bounds.map((entry) => entry.y));
  const maxX = Math.max(...bounds.map((entry) => entry.x + entry.width));
  const maxY = Math.max(...bounds.map((entry) => entry.y + entry.height));
  return { x: round(minX), y: round(minY), width: round(maxX - minX), height: round(maxY - minY) };
}

/**
 * The ellipse a circle of the given radius takes on the ground: the projection squeezes the disc
 * sideways by cos(30deg) and flattens it to half its height, and turns it a quarter turn on the way.
 */
export function groundDisc(radius: number): { rx: number; ry: number } {
  const half = radius / Math.SQRT2;
  return {
    rx: round(iso(half, -half, 0).x),
    ry: round(iso(half, half, 0).y),
  };
}

/**
 * The outline of a box and the three edges its visible faces meet on. Drawing them apart is what
 * separates a drawn object from a wireframe: the outline carries the weight, the internal edges
 * only say where one face turns into the next.
 */
export function boxEdges(box: Box, origin: Point): { silhouette: string; internal: string } {
  const point = (x: number, y: number, z: number) => place(iso(x, y, z), origin);
  const farTop = point(box.x0, box.y0, box.z1);
  const eastTop = point(box.x1, box.y0, box.z1);
  const nearTop = point(box.x1, box.y1, box.z1);
  const westTop = point(box.x0, box.y1, box.z1);
  const eastBottom = point(box.x1, box.y0, box.z0);
  const nearBottom = point(box.x1, box.y1, box.z0);
  const westBottom = point(box.x0, box.y1, box.z0);
  return {
    silhouette: polyline([farTop, eastTop, eastBottom, nearBottom, westBottom, westTop, farTop]),
    internal: [
      polyline([eastTop, nearTop]),
      polyline([nearTop, westTop]),
      polyline([nearTop, nearBottom]),
    ].join(' '),
  };
}

/** A disc lying on the ground plane, as the ellipse the projection gives it. */
export interface Disc {
  cx: number;
  cy: number;
  rx: number;
  ry: number;
}

/**
 * A closed polygon with rounded corners, the way a drawn object has them: every corner is pulled
 * back along its two edges and joined by a curve. Hairline draws its figures this way, and it is
 * the difference between a drawn object and a wireframe.
 */
export function roundPolygon(points: Point[], radius: number): string {
  const count = points.length;
  if (count < 3) return polygon(points);
  const parts: string[] = [];
  for (let index = 0; index < count; index += 1) {
    const current = points[index];
    const previous = points[(index - 1 + count) % count];
    const next = points[(index + 1) % count];
    if (current === undefined || previous === undefined || next === undefined) continue;
    const toPrevious = { x: previous.x - current.x, y: previous.y - current.y };
    const toNext = { x: next.x - current.x, y: next.y - current.y };
    const previousLength = Math.hypot(toPrevious.x, toPrevious.y);
    const nextLength = Math.hypot(toNext.x, toNext.y);
    if (previousLength === 0 || nextLength === 0) continue;
    const trim = Math.min(radius, previousLength / 2, nextLength / 2);
    const start = {
      x: current.x + (toPrevious.x / previousLength) * trim,
      y: current.y + (toPrevious.y / previousLength) * trim,
    };
    const end = {
      x: current.x + (toNext.x / nextLength) * trim,
      y: current.y + (toNext.y / nextLength) * trim,
    };
    // One continuous subpath: the first corner opens it, the rest continue with an explicit
    // straight segment. The line command has to be written out - a bare coordinate pair after a
    // quadratic is read as another curve, not as the edge between the two corners.
    parts.push(
      `${index === 0 ? 'M' : 'L'} ${round(start.x)} ${round(start.y)} Q ${round(current.x)} ${round(current.y)} ${round(end.x)} ${round(end.y)}`,
    );
  }
  return `${parts.join(' ')} Z`;
}

/** The six corners of a box's outline, in the order a drawn silhouette follows them. */
export function boxOutline(box: Box, origin: Point): Point[] {
  const point = (x: number, y: number, z: number) => place(iso(x, y, z), origin);
  return [
    point(box.x0, box.y0, box.z1),
    point(box.x1, box.y0, box.z1),
    point(box.x1, box.y0, box.z0),
    point(box.x1, box.y1, box.z0),
    point(box.x0, box.y1, box.z0),
    point(box.x0, box.y1, box.z1),
  ];
}

/**
 * A drum standing on the ground: its base, the two lines that carry its silhouette and its top. The
 * top ellipse is drawn over the base, so the band between them reads as the drum's side.
 */
export function groundCylinder(
  x: number,
  y: number,
  radius: number,
  height: number,
  origin: Point,
): { base: Disc; top: Disc; sides: string } {
  const { rx, ry } = groundDisc(radius);
  const base = place(iso(x, y, 0), origin);
  const top = place(iso(x, y, height), origin);
  return {
    base: { cx: round(base.x), cy: round(base.y), rx, ry },
    top: { cx: round(top.x), cy: round(top.y), rx, ry },
    sides: [
      polyline([
        { x: base.x - rx, y: base.y },
        { x: top.x - rx, y: top.y },
      ]),
      polyline([
        { x: base.x + rx, y: base.y },
        { x: top.x + rx, y: top.y },
      ]),
    ].join(' '),
  };
}

/* ------------------------------------------------------------------ *
 * Polygon geometry.
 *
 * The layout guards work on each figure's projected silhouette rather than on the axis-aligned box
 * the drawing happens to be built from: an isometric body is a slanted hexagon, and a rectangle
 * check would ban every line that merely grazes a corner of empty air. A convex hull per figure is
 * the shape the eye actually reads, so collision, clearance and balance are all measured against it.
 * ------------------------------------------------------------------ */

/** Flattening tolerance for the predicates below; scene coordinates are multiples of 1/2 and sqrt(3)/2. */
const POLY_EPS = 1e-6;

/** The straight-line distance between two points. */
export function dist(a: Point, b: Point): number {
  return Math.hypot(b.x - a.x, b.y - a.y);
}

/** The mean of a set of points: a figure's centre of silhouette, for facing tests. */
export function centroid(points: readonly Point[]): Point {
  let sumX = 0;
  let sumY = 0;
  for (const point of points) {
    sumX += point.x;
    sumY += point.y;
  }
  return { x: sumX / points.length, y: sumY / points.length };
}

/** Andrew's monotone chain: the convex hull of a point set, counter-clockwise, no repeated ends. */
export function convexHull(points: readonly Point[]): Point[] {
  const seen = new Set<string>();
  const ordered = [...points]
    .filter((point) => {
      const key = `${point.x},${point.y}`;
      if (seen.has(key)) return false;
      seen.add(key);
      return true;
    })
    .sort((a, b) => a.x - b.x || a.y - b.y);
  if (ordered.length <= 2) return ordered;

  const cross = (o: Point, a: Point, b: Point): number =>
    (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x);

  const lower: Point[] = [];
  for (const point of ordered) {
    while (
      lower.length >= 2 &&
      cross(lower[lower.length - 2] as Point, lower[lower.length - 1] as Point, point) <= POLY_EPS
    ) {
      lower.pop();
    }
    lower.push(point);
  }
  const upper: Point[] = [];
  for (let index = ordered.length - 1; index >= 0; index -= 1) {
    const point = ordered[index] as Point;
    while (
      upper.length >= 2 &&
      cross(upper[upper.length - 2] as Point, upper[upper.length - 1] as Point, point) <= POLY_EPS
    ) {
      upper.pop();
    }
    upper.push(point);
  }
  lower.pop();
  upper.pop();
  return [...lower, ...upper];
}

/** The closed edge list of a polygon, in order. */
export function polygonEdges(poly: readonly Point[]): [Point, Point][] {
  const edges: [Point, Point][] = [];
  for (let index = 0; index < poly.length; index += 1) {
    edges.push([poly[index] as Point, poly[(index + 1) % poly.length] as Point]);
  }
  return edges;
}

/** Distance from a point to a segment. */
export function distanceToSegment(p: Point, a: Point, b: Point): number {
  const dx = b.x - a.x;
  const dy = b.y - a.y;
  const lengthSq = dx * dx + dy * dy;
  if (lengthSq === 0) return dist(p, a);
  const t = Math.max(0, Math.min(1, ((p.x - a.x) * dx + (p.y - a.y) * dy) / lengthSq));
  return Math.hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy));
}

/** Distance from a point to a polygon's boundary - zero when the point sits on an edge. */
export function distanceToPolygon(p: Point, poly: readonly Point[]): number {
  let nearest = Number.POSITIVE_INFINITY;
  for (const [a, b] of polygonEdges(poly)) {
    nearest = Math.min(nearest, distanceToSegment(p, a, b));
  }
  return nearest;
}

/**
 * Where a point lies against a polygon. `on` is exact enough for a stop that was computed from the
 * same corners the hull came from, so the test can demand a stop sit on its figure.
 */
export function pointLocation(p: Point, poly: readonly Point[]): 'in' | 'on' | 'out' {
  let inside = false;
  for (const [a, b] of polygonEdges(poly)) {
    if (distanceToSegment(p, a, b) <= POLY_EPS) return 'on';
    if (a.y > p.y !== b.y > p.y) {
      const xAtY = a.x + ((p.y - a.y) / (b.y - a.y)) * (b.x - a.x);
      if (p.x < xAtY) inside = !inside;
    }
  }
  return inside ? 'in' : 'out';
}

function orient(a: Point, b: Point, c: Point): number {
  return (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x);
}

/**
 * Whether two segments properly cross: each straddles the other's line. Touching endpoints and
 * collinear overlaps are not crossings, which keeps a leg that merely meets its own station's hull
 * from being reported as entering it.
 */
export function segmentsCross(a: Point, b: Point, c: Point, d: Point): boolean {
  const sign = (value: number): number => (value > POLY_EPS ? 1 : value < -POLY_EPS ? -1 : 0);
  const o1 = sign(orient(a, b, c));
  const o2 = sign(orient(a, b, d));
  const o3 = sign(orient(c, d, a));
  const o4 = sign(orient(c, d, b));
  return o1 * o2 < 0 && o3 * o4 < 0;
}

/**
 * Whether the open segment enters a polygon's interior. Endpoints standing exactly on the boundary
 * do not count - that is what a link's stop looks like - but a crossing through an edge does.
 */
export function segmentEntersPolygon(a: Point, b: Point, poly: readonly Point[]): boolean {
  if (pointLocation(a, poly) === 'in' || pointLocation(b, poly) === 'in') return true;
  for (const [c, d] of polygonEdges(poly)) {
    if (segmentsCross(a, b, c, d)) return true;
  }
  return false;
}

/** Whether two polygons share any interior: an edge of either one crossing into the other. */
export function polygonsOverlap(a: readonly Point[], b: readonly Point[]): boolean {
  for (const [p, q] of polygonEdges(a)) {
    if (segmentEntersPolygon(p, q, b)) return true;
  }
  for (const [p, q] of polygonEdges(b)) {
    if (segmentEntersPolygon(p, q, a)) return true;
  }
  return false;
}

/** The SVG transform that carries a figure's local projection into the scene, scale included. */
export function placeTransform(at: Point, scale: number = 1): string {
  return scale === 1 ? `translate(${at.x} ${at.y})` : `translate(${at.x} ${at.y}) scale(${scale})`;
}
