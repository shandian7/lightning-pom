// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { GATE_SCENE_GEOMETRY, GateArt } from './GateArt';
import {
  distanceToPolygon,
  polyline,
  segmentEntersPolygon,
  segmentsCross,
  type Point,
} from './gate/iso';
import { LABEL_BOXES, SCENE, STATIONS, TOP_SAFE_MARGIN } from './gate/layout';
import type { StationId } from './gate/layout';

/**
 * The sign-in figure is drawn by code, so nothing on it may float: every link touches the silhouette
 * it names, no line crosses another or runs through a figure, and every label stands one even gap off
 * its own outline. These checks are guards on those invariants - they recompute them from the
 * exported geometry rather than pinning any coordinate, so the layout can be re-balanced freely as
 * long as the relationships hold.
 */

const { arrivals, hulls, centers, labelGap, labels, legs, stops } = GATE_SCENE_GEOMETRY;

/** The settled constants pass through a four-decimal round trip, so comparisons allow a whisper. */
const EPS = 5e-3;

function unit(dx: number, dy: number): Point {
  const length = Math.hypot(dx, dy) || 1;
  return { x: dx / length, y: dy / length };
}

function dot(a: Point, b: Point): number {
  return a.x * b.x + a.y * b.y;
}

/** A label's estimated rendered box: the anchor is the bottom-centre of the chip. */
function labelBox(station: StationId): { x0: number; y0: number; x1: number; y1: number } {
  const size = LABEL_BOXES[station];
  return {
    x0: labels[station].x - size.w / 2,
    y0: labels[station].y - size.h,
    x1: labels[station].x + size.w / 2,
    y1: labels[station].y,
  };
}

function boxesOverlap(
  a: { x0: number; y0: number; x1: number; y1: number },
  b: { x0: number; y0: number; x1: number; y1: number },
): boolean {
  return a.x0 < b.x1 && b.x0 < a.x1 && a.y0 < b.y1 && b.y0 < a.y1;
}

function boxEdges(box: { x0: number; y0: number; x1: number; y1: number }): [Point, Point][] {
  const corners = [
    { x: box.x0, y: box.y0 },
    { x: box.x1, y: box.y0 },
    { x: box.x1, y: box.y1 },
    { x: box.x0, y: box.y1 },
  ];
  return corners.map((corner, index) => [corner, corners[(index + 1) % corners.length] ?? corner]);
}

/** The mean of the four silhouettes' centres: where "outward" is measured against. */
const sceneCenter = (() => {
  let sumX = 0;
  let sumY = 0;
  for (const station of STATIONS) {
    sumX += centers[station].x;
    sumY += centers[station].y;
  }
  return { x: sumX / STATIONS.length, y: sumY / STATIONS.length };
})();

afterEach(() => {
  cleanup();
});

describe('the gate scene geometry', () => {
  it('ends every link on the silhouette it joins, facing out of the picture', () => {
    expect(stops.map((stop) => stop.station)).toEqual([
      'console',
      'builds',
      'machines',
      'machines',
      'plane',
    ]);

    stops.forEach((stop) => {
      // On the figure: the point lies on its silhouette boundary.
      expect(distanceToPolygon(stop.point, hulls[stop.station])).toBeLessThanOrEqual(EPS);
      // Facing the middle of the scene, never back into its own figure.
      const outward = unit(
        stop.point.x - centers[stop.station].x,
        stop.point.y - centers[stop.station].y,
      );
      const inward = unit(
        sceneCenter.x - centers[stop.station].x,
        sceneCenter.y - centers[stop.station].y,
      );
      expect(dot(outward, inward)).toBeGreaterThan(0);
    });

    // The rack's two ports face their own neighbours: one towards the build bay, one towards the plane.
    const rackArrive = stops[2]?.point as Point;
    const rackDepart = stops[3]?.point as Point;
    const toBuilds = unit(
      centers.builds.x - centers.machines.x,
      centers.builds.y - centers.machines.y,
    );
    const toPlane = unit(
      centers.plane.x - centers.machines.x,
      centers.plane.y - centers.machines.y,
    );
    expect(
      dot(unit(rackArrive.x - centers.machines.x, rackArrive.y - centers.machines.y), toBuilds),
    ).toBeGreaterThan(0);
    expect(
      dot(unit(rackDepart.x - centers.machines.x, rackDepart.y - centers.machines.y), toPlane),
    ).toBeGreaterThan(0);
  });

  it('rides one ring, in the order the figures stand round the scene', () => {
    expect(legs).toHaveLength(stops.length);
    legs.forEach((leg, index) => {
      expect(leg.from).toBe(stops[index]?.point);
      expect(leg.to).toBe(stops[(index + 1) % stops.length]?.point);
    });

    const lengths = legs.map((leg) => Math.hypot(leg.to.x - leg.from.x, leg.to.y - leg.from.y));
    const total = lengths.reduce((sum, length) => sum + length, 0);
    expect(arrivals.console).toBe(0);
    expect(arrivals.builds).toBeCloseTo((lengths[0] ?? 0) / total, 6);
    expect(arrivals.machines).toBeCloseTo(((lengths[0] ?? 0) + (lengths[1] ?? 0)) / total, 6);
    expect(arrivals.plane).toBeCloseTo(
      ((lengths[0] ?? 0) + (lengths[1] ?? 0) + (lengths[2] ?? 0) + (lengths[3] ?? 0)) / total,
      6,
    );
    expect(arrivals.console).toBeLessThan(arrivals.builds);
    expect(arrivals.builds).toBeLessThan(arrivals.machines);
    expect(arrivals.machines).toBeLessThan(arrivals.plane);
    expect(arrivals.plane).toBeLessThan(1);
  });

  it('never crosses a line with another, nor runs through a figure it does not end at', () => {
    for (let first = 0; first < legs.length; first += 1) {
      for (let second = first + 1; second < legs.length; second += 1) {
        const a = legs[first];
        const b = legs[second];
        if (a === undefined || b === undefined) continue;
        // Neighbouring legs share an end, so only the ones that do not meet are compared.
        const neighbours =
          Math.abs(first - second) === 1 || Math.abs(first - second) === legs.length - 1;
        if (neighbours) continue;
        expect(segmentsCross(a.from, a.to, b.from, b.to)).toBe(false);
      }
    }

    legs.forEach((leg) => {
      STATIONS.forEach((station) => {
        const touches = stops.some(
          (stop) => (stop.point === leg.from || stop.point === leg.to) && stop.station === station,
        );
        if (touches) return;
        expect(segmentEntersPolygon(leg.from, leg.to, hulls[station])).toBe(false);
      });
    });
  });

  it('lifts every label one even gap off its own silhouette, clear of links and edges', () => {
    STATIONS.forEach((station) => {
      // One global gap, along the figure's outward direction.
      expect(distanceToPolygon(labels[station], hulls[station])).toBeCloseTo(labelGap, 3);
      const box = labelBox(station);
      for (const clearance of [box.x0, SCENE.width - box.x1, box.y0, SCENE.height - box.y1]) {
        expect(clearance).toBeGreaterThanOrEqual(8);
      }
      // No link passes through a label chip.
      for (const leg of legs) {
        for (const edge of boxEdges(box)) {
          expect(segmentsCross(edge[0], edge[1], leg.from, leg.to)).toBe(false);
        }
      }
    });
    // And no two chips overlap.
    for (let first = 0; first < STATIONS.length; first += 1) {
      for (let second = first + 1; second < STATIONS.length; second += 1) {
        expect(
          boxesOverlap(
            labelBox(STATIONS[first] as StationId),
            labelBox(STATIONS[second] as StationId),
          ),
        ).toBe(false);
      }
    }
  });

  it('keeps the composition balanced with clear air around it', () => {
    let minX = Number.POSITIVE_INFINITY;
    let maxX = Number.NEGATIVE_INFINITY;
    let minY = Number.POSITIVE_INFINITY;
    let maxY = Number.NEGATIVE_INFINITY;
    for (const station of STATIONS) {
      for (const p of hulls[station]) {
        minX = Math.min(minX, p.x);
        maxX = Math.max(maxX, p.x);
        minY = Math.min(minY, p.y);
        maxY = Math.max(maxY, p.y);
      }
      const box = labelBox(station);
      minX = Math.min(minX, box.x0);
      maxX = Math.max(maxX, box.x1);
      minY = Math.min(minY, box.y0);
      maxY = Math.max(maxY, box.y1);
    }
    expect(Math.abs(minX - (SCENE.width - maxX))).toBeLessThanOrEqual(8);
    expect(Math.abs(minY - (SCENE.height - maxY))).toBeLessThanOrEqual(8);
    // The figures themselves keep the headline's margin, labels a little less.
    let hullTop = Number.POSITIVE_INFINITY;
    for (const station of STATIONS) {
      for (const p of hulls[station]) hullTop = Math.min(hullTop, p.y);
    }
    expect(hullTop).toBeGreaterThanOrEqual(TOP_SAFE_MARGIN);
  });
});

describe('the gate scene', () => {
  it('draws the four processes, the lines between them and the labels that name them', () => {
    render(<GateArt />);
    const scene = document.querySelector('.lp-gate-scene');
    expect(scene).not.toBeNull();
    expect(scene?.getAttribute('role')).toBe('img');
    expect(scene?.querySelectorAll('.lp-gate-figure')).toHaveLength(4);
    expect(scene?.querySelectorAll('.lp-gate-links path')).toHaveLength(legs.length);
    expect(scene?.querySelector('.lp-gate-carrier')).not.toBeNull();

    const chips = [...(scene?.querySelectorAll('.lp-gate-label') ?? [])];
    expect(chips.map((chip) => chip.textContent)).toEqual(['机器', '控制面', '控制台', '构建']);
    // The labels ride the same coordinate system as the art: percent of the scene box.
    STATIONS.forEach((_station, index) => {
      const style = (chips[index] as HTMLElement | undefined)?.style;
      expect(style?.getPropertyValue('--lp-label-x')).toMatch(/%$/);
      expect(style?.getPropertyValue('--lp-label-y')).toMatch(/%$/);
    });

    // The carrier rides the very path the lines draw, so it can never drift off the drawing.
    const art = scene?.querySelector('.lp-gate-art');
    const expectedCarrier = polyline([
      ...stops.map((stop) => stop.point),
      stops[0]?.point ?? { x: 0, y: 0 },
    ]);
    expect((art as SVGElement | null)?.style.getPropertyValue('--lp-carrier-path')).toBe(
      `path("${expectedCarrier}")`,
    );
    const drawn = [...(scene?.querySelectorAll('.lp-gate-links path') ?? [])].map((path) =>
      path.getAttribute('d'),
    );
    expect(drawn).toEqual(legs.map((leg) => polyline([leg.from, leg.to])));
  });
});
