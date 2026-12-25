// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import {
  boundsOf,
  centroid,
  convexHull,
  iso,
  polygonEdges,
  type Box,
  type Bounds,
  type Point,
} from './iso';

/**
 * The stations' layout, in one place.
 *
 * Every figure owns a local geometry: the projection module places its corners around its own origin,
 * and that is the only form its shape ever takes in code. The scene then carries each figure through a
 * single transform - origin plus one scale - so a re-proportioning (the control plane reads a touch
 * larger than the rest) moves the drawing, its hull, its link stops and its label together, with no
 * second set of coordinates to forget.
 *
 * <p>The rings between the stations are described once here too: each figure offers an arrive and a
 * depart port on its silhouette, and the ring joins them in carrier order. The exported hulls are the
 * figures' true projected silhouettes, which the tests hold the links against.
 */

/** The scene's canvas: 5:4, the shape of the brand panel's figure area. */
export const SCENE = { width: 400, height: 320 } as const;

export type StationId = 'machines' | 'plane' | 'console' | 'builds';

/** The order the labels are laid out in the scene, and the carrier visits them. */
export const STATIONS: readonly StationId[] = ['machines', 'plane', 'console', 'builds'];

/** How far a label anchor stands off its figure's silhouette, along the outward normal. */
export const LABEL_GAP = 14;

/** A label's rendered box estimate, by station, for clearance checks (dot + text width). */
export const LABEL_BOXES: Record<StationId, { w: number; h: number }> = {
  machines: { w: 60, h: 18 },
  plane: { w: 88, h: 18 },
  console: { w: 56, h: 18 },
  builds: { w: 50, h: 18 },
};

/** The top margin the whole composition keeps clear, so nothing crowds the headline above. */
export const TOP_SAFE_MARGIN = 16;

/** How close a label may come to the canvas edge before it costs the layout. */
export const LABEL_MARGIN = 10;

/* ------------------------------------------------------------------ *
 * Local geometry - the drawing's own numbers, shared by the render and the hulls.
 * ------------------------------------------------------------------ */

/** The machine rack: a solid cabinet, its blades standing on the panel in front of it. */
export const CABINET = {
  box: { x0: 0, x1: 74, y0: 0, y1: 34, z0: 0, z1: 86 },
  blades: {
    count: 8,
    width: 12.5,
    pitch: 7.8,
    x0: 5,
    depth: 4,
    height: 66,
    z0: 8,
    pulledDepth: 12,
    pulledIndex: 3,
  },
} as const;

/** The control plane: a platform with the session hub at its centre and its stores around it. */
export const DECK = {
  floor: { x0: 0, x1: 86, y0: 0, y1: 86, z0: 0, z1: 0 },
  hub: { radius: 15, height: 12 },
  satellite: { size: 10, height: 3, radius: 30, count: 6 },
  store: { radius: 7, height: 9, distance: 34 },
  ticks: 24,
} as const;

export const DECK_CENTER = { x: 43, y: 43 } as const;

/** The build runner: its gantry over a stack of finished artifacts, one still on the hook. */
export const RUNNER = {
  pad: { x0: 0, x1: 76, y0: 0, y1: 30, z0: 0, z1: 3 },
  mast: { width: 8, height: 88, span: 68 },
  hook: { x: 40, drop: 38 },
  crates: [
    { x0: 28, x1: 54, y0: 12, y1: 30, z0: 3, z1: 23 },
    { x0: 32, x1: 52, y0: 16, y1: 28, z0: 23, z1: 39 },
  ],
  hanging: { x0: 30, x1: 52, y0: -8, y1: 8, z0: 14, z1: 36 },
} as const;

/** The operator console: a terminal window standing on the ground, its wall facing the viewer. */
export const CONSOLE = {
  panel: { width: 124, height: 70, depth: 24 },
  lip: { size: 8 },
  rail: { overhang: 4, thickness: 5, top: -6, bottom: -14 },
} as const;

export const BLADES = Array.from({ length: CABINET.blades.count }, (_unused, index) => {
  const x0 = CABINET.blades.x0 + index * CABINET.blades.pitch;
  const pulled = index === CABINET.blades.pulledIndex;
  return {
    index,
    pulled,
    x0,
    width: CABINET.blades.width,
    z0: CABINET.blades.z0,
    z1: CABINET.blades.z0 + CABINET.blades.height,
    /** The face of the blade sits on the rack's panel; a pulled one stands further out. */
    front: CABINET.box.y1 + (pulled ? CABINET.blades.pulledDepth : 0),
    back: CABINET.box.y1 - CABINET.blades.depth,
  };
});

export const SATELLITES = Array.from({ length: DECK.satellite.count }, (_unused, index) => {
  const angle = (index * 2 * Math.PI) / DECK.satellite.count;
  const x = DECK_CENTER.x + DECK.satellite.radius * Math.cos(angle);
  const y = DECK_CENTER.y + DECK.satellite.radius * Math.sin(angle);
  const half = DECK.satellite.size / 2;
  return {
    x,
    y,
    box: {
      x0: x - half,
      x1: x + half,
      y0: y - half,
      y1: y + half,
      z0: 0,
      z1: DECK.satellite.height,
    },
  };
});

/* ------------------------------------------------------------------ *
 * Silhouettes: every point the projection can show, per figure.
 * ------------------------------------------------------------------ */

function boxCorners(box: Box): Point[] {
  return [
    iso(box.x0, box.y0, box.z0),
    iso(box.x1, box.y0, box.z0),
    iso(box.x1, box.y1, box.z0),
    iso(box.x0, box.y1, box.z0),
    iso(box.x0, box.y0, box.z1),
    iso(box.x1, box.y0, box.z1),
    iso(box.x1, box.y1, box.z1),
    iso(box.x0, box.y1, box.z1),
  ];
}

/** The rim of a disc standing on the ground, as eight points of its elliptical image. */
function discPoints(cx: number, cy: number, radius: number, z: number): Point[] {
  return Array.from({ length: 8 }, (_unused, index) => {
    const angle = (index * 2 * Math.PI) / 8;
    return iso(cx + radius * Math.cos(angle), cy + radius * Math.sin(angle), z);
  });
}

/** The machine rack's silhouette: the cabinet, plus the blades standing proud of its panel. */
export function cabinetOutline(): Point[] {
  const points = boxCorners(CABINET.box);
  for (const blade of BLADES) {
    points.push(
      iso(blade.x0, blade.back, blade.z1),
      iso(blade.x0 + blade.width, blade.back, blade.z1),
      iso(blade.x0, blade.front, blade.z1),
      iso(blade.x0 + blade.width, blade.front, blade.z1),
    );
  }
  return points;
}

/** The control plane's silhouette: the platform, its hub, its store and the fleet satellites. */
export function deckOutline(): Point[] {
  const storeY = DECK_CENTER.y - DECK.store.distance;
  return [
    ...boxCorners(DECK.floor),
    ...discPoints(DECK_CENTER.x, DECK_CENTER.y, DECK.hub.radius, 0),
    ...discPoints(DECK_CENTER.x, DECK_CENTER.y, DECK.hub.radius, DECK.hub.height),
    ...discPoints(DECK_CENTER.x, storeY, DECK.store.radius, 0),
    ...discPoints(DECK_CENTER.x, storeY, DECK.store.radius, DECK.store.height),
    ...SATELLITES.flatMap((satellite) => boxCorners(satellite.box)),
  ];
}

/** The build runner's silhouette: the pad, the two masts, the arm, the crates and the hanging load. */
export function runnerOutline(): Point[] {
  const { mast, pad } = RUNNER;
  const arm: Box = {
    x0: 0,
    x1: mast.span + mast.width,
    y0: 0,
    y1: mast.width,
    z0: mast.height - 5,
    z1: mast.height,
  };
  const legs: Box[] = [
    { x0: 0, x1: mast.width, y0: 0, y1: mast.width, z0: pad.z1, z1: mast.height },
    {
      x0: mast.span,
      x1: mast.span + mast.width,
      y0: 0,
      y1: mast.width,
      z0: pad.z1,
      z1: mast.height,
    },
  ];
  return [
    ...boxCorners(pad),
    ...legs.flatMap((leg) => boxCorners(leg)),
    ...boxCorners(arm),
    ...RUNNER.crates.flatMap((crate) => boxCorners(crate)),
    ...boxCorners(RUNNER.hanging),
  ];
}

/** The operator console's silhouette: the window wall, the side lip and the foot rail. */
export function consoleOutline(): Point[] {
  const { width, height, depth } = CONSOLE.panel;
  const wall = (u: number, v: number): Point => iso(u, depth, height - v);
  const lip = CONSOLE.lip.size;
  return [
    wall(0, 0),
    wall(width, 0),
    wall(width, height),
    wall(0, height),
    ...boxCorners({
      x0: width / 2 - lip / 2,
      x1: width / 2 + lip / 2,
      y0: depth / 2 - lip / 2,
      y1: depth / 2 + lip / 2,
      z0: height,
      z1: height + lip,
    }),
    ...boxCorners({
      x0: -CONSOLE.rail.overhang,
      x1: width + CONSOLE.rail.overhang,
      y0: depth / 2 - CONSOLE.rail.thickness / 2,
      y1: depth / 2 + CONSOLE.rail.thickness / 2,
      z0: CONSOLE.rail.bottom,
      z1: CONSOLE.rail.top,
    }),
  ];
}

/* ------------------------------------------------------------------ *
 * Descriptors and their world images.
 * ------------------------------------------------------------------ */

export type FigureSpec = {
  id: StationId;
  /** Where the figure's local origin lands in the scene. */
  origin: Point;
  /** The one scale the drawing, hull, ports and label all share. */
  scale: number;
  /** The figure's visible silhouette in local projection coordinates. */
  outline(): Point[];
  /** Where a link touches the figure: the port a carrier arrives at and the one it leaves from. */
  ports: { arrive: Point; depart: Point };
  /** The label's anchor on the silhouette and the direction it is lifted away in. */
  label: { base: Point; normal: Point };
};

const LOCAL_HULLS: Record<StationId, readonly Point[]> = {
  machines: convexHull(cabinetOutline()),
  plane: convexHull(deckOutline()),
  console: convexHull(consoleOutline()),
  builds: convexHull(runnerOutline()),
};

/** Each label's preferred outward direction, settled with the layout search. */
const LABEL_PREFERRED: Record<StationId, Point> = {
  machines: { x: -0.2402, y: -0.9707 },
  plane: { x: -0.6539, y: -0.7566 },
  console: { x: 0.6784, y: 0.7347 },
  builds: { x: 0.3304, y: 0.9438 },
};

/**
 * The silhouette edge that faces a direction most squarely while keeping its label on the canvas,
 * as the pair a label stands on: its midpoint and the edge's outward normal. Anchoring on an edge -
 * not a corner - is what makes the label's distance to the outline exactly the gap, whichever way
 * the outline turns there.
 */
function edgeAnchor(
  hull: readonly Point[],
  preferred: Point,
  origin: Point,
  scale: number,
  boxSize: { w: number; h: number },
): { base: Point; normal: Point } {
  const center = centroid(hull);
  const candidates: { base: Point; normal: Point; score: number; clearance: number }[] = [];
  for (const [a, b] of polygonEdges(hull)) {
    const edgeX = b.x - a.x;
    const edgeY = b.y - a.y;
    const length = Math.hypot(edgeX, edgeY) || 1;
    let normal = { x: edgeY / length, y: -edgeX / length };
    const mid = { x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 };
    if ((mid.x - center.x) * normal.x + (mid.y - center.y) * normal.y < 0) {
      normal = { x: -normal.x, y: -normal.y };
    }
    const label = {
      x: origin.x + mid.x * scale + normal.x * LABEL_GAP,
      y: origin.y + mid.y * scale + normal.y * LABEL_GAP,
    };
    // Clearance is measured on the label's rendered chip, not the bare anchor: the half-width of
    // the text is what would actually cross the canvas edge.
    const clearance = Math.min(
      label.x - boxSize.w / 2,
      SCENE.width - (label.x + boxSize.w / 2),
      label.y - boxSize.h,
      SCENE.height - label.y,
    );
    candidates.push({
      base: mid,
      normal,
      clearance,
      score: normal.x * preferred.x + normal.y * preferred.y,
    });
  }
  const roomy = candidates.filter((entry) => entry.clearance >= LABEL_MARGIN);
  const pool = roomy.length > 0 ? roomy : candidates;
  pool.sort((a, b) => b.score - a.score);
  const best = pool[0] ?? { base: { x: 0, y: 0 }, normal: { x: 1, y: 0 } };
  return { base: best.base, normal: best.normal };
}

/** Where each label stands off its figure, from the silhouette edge facing out of the picture. */
const LABEL_ANCHORS: Record<StationId, { base: Point; normal: Point }> = {
  machines: edgeAnchor(
    LOCAL_HULLS.machines,
    LABEL_PREFERRED.machines,
    { x: 48.6795, y: 144 },
    1,
    LABEL_BOXES.machines,
  ),
  plane: edgeAnchor(
    LOCAL_HULLS.plane,
    LABEL_PREFERRED.plane,
    { x: 201.4783, y: 31.48 },
    1.2,
    LABEL_BOXES.plane,
  ),
  console: edgeAnchor(
    LOCAL_HULLS.console,
    LABEL_PREFERRED.console,
    { x: 244.6573, y: 197.1111 },
    1,
    LABEL_BOXES.console,
  ),
  builds: edgeAnchor(
    LOCAL_HULLS.builds,
    LABEL_PREFERRED.builds,
    { x: 135.9167, y: 234.8571 },
    1,
    LABEL_BOXES.builds,
  ),
};

/**
 * The four descriptors. Origin and scale place each figure; the ports are where the ring touches it
 * (arriving from one neighbour, leaving for the next) and the label anchor is lifted off along its
 * normal. These values are the settled result of a beam search over balanced, collision-free rings -
 * the test holds them to the geometric invariants rather than to the numbers.
 */
export const FIGURES: Record<StationId, FigureSpec> = {
  machines: {
    id: 'machines',
    origin: { x: 48.6795, y: 144 },
    scale: 1,
    outline: cabinetOutline,
    ports: {
      arrive: { x: 56.7247, y: 41.25 },
      depart: { x: 64.0859, y: -27.5 },
    },
    label: LABEL_ANCHORS.machines,
  },
  plane: {
    id: 'plane',
    origin: { x: 201.4783, y: 31.48 },
    scale: 1.2,
    outline: deckOutline,
    ports: {
      arrive: { x: 18.6195, y: 75.25 },
      depart: { x: 18.6195, y: 75.25 },
    },
    label: LABEL_ANCHORS.plane,
  },
  console: {
    id: 'console',
    origin: { x: 244.6573, y: 197.1111 },
    scale: 1,
    outline: consoleOutline,
    ports: {
      arrive: { x: -20.7846, y: -5.5 },
      depart: { x: -20.7846, y: -5.5 },
    },
    label: LABEL_ANCHORS.console,
  },
  builds: {
    id: 'builds',
    origin: { x: 135.9167, y: 234.8571 },
    scale: 1,
    outline: runnerOutline,
    ports: {
      arrive: { x: 32.909, y: -69 },
      depart: { x: 32.909, y: -69 },
    },
    label: LABEL_ANCHORS.builds,
  },
};

/** The one transform from a figure's local projection into the scene. */
export function toWorld(spec: FigureSpec, point: Point): Point {
  return {
    x: spec.origin.x + point.x * spec.scale,
    y: spec.origin.y + point.y * spec.scale,
  };
}

function mapStations<T>(read: (spec: FigureSpec) => T): Record<StationId, T> {
  return {
    machines: read(FIGURES.machines),
    plane: read(FIGURES.plane),
    console: read(FIGURES.console),
    builds: read(FIGURES.builds),
  };
}

/** Each figure's silhouette in scene coordinates - the polygon the links must respect. */
export const HULLS: Record<StationId, readonly Point[]> = mapStations((spec) =>
  convexHull(spec.outline().map((point) => toWorld(spec, point))),
);

/** Each silhouette's centre, for the facing tests. */
export const CENTERS: Record<StationId, Point> = mapStations((spec) => centroid(HULLS[spec.id]));

/**
 * The stops the carrier rides, in order around the picture: the console, the build bay, the machine
 * rack (where it arrives at one port and leaves at the other), the control plane and home again.
 */
export const STOPS: { station: StationId; point: Point }[] = [
  { station: 'console', point: toWorld(FIGURES.console, FIGURES.console.ports.arrive) },
  { station: 'builds', point: toWorld(FIGURES.builds, FIGURES.builds.ports.arrive) },
  { station: 'machines', point: toWorld(FIGURES.machines, FIGURES.machines.ports.arrive) },
  { station: 'machines', point: toWorld(FIGURES.machines, FIGURES.machines.ports.depart) },
  { station: 'plane', point: toWorld(FIGURES.plane, FIGURES.plane.ports.arrive) },
];

/** The legs of the ring, in the order the carrier rides them. */
export const LEGS: { name: string; from: Point; to: Point }[] = STOPS.map((stop, index) => {
  const next = STOPS[(index + 1) % STOPS.length] as { station: StationId; point: Point };
  return {
    name: `${stop.station}-${next.station}`,
    from: stop.point,
    to: next.point,
  };
});

/** Where each label stands: the anchor pushed off the silhouette by one global gap. */
export const LABELS: Record<StationId, Point> = mapStations((spec) => ({
  x: spec.origin.x + spec.label.base.x * spec.scale + spec.label.normal.x * LABEL_GAP,
  y: spec.origin.y + spec.label.base.y * spec.scale + spec.label.normal.y * LABEL_GAP,
}));

/** Each figure's local hit area: the pointer takes the whole silhouette, not just the outline. */
export const HITS: Record<StationId, Bounds> = mapStations((spec) => boundsOf(spec.outline()));
