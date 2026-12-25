// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useEffect, useState, type CSSProperties } from 'react';
import { t } from '../i18n/i18n';
import { polyline } from './gate/iso';
import {
  CABINET,
  CENTERS,
  CONSOLE,
  DECK,
  HULLS,
  LABEL_GAP,
  LABELS,
  LEGS,
  RUNNER,
  SCENE,
  STATIONS,
  STOPS,
} from './gate/layout';
import type { StationId } from './gate/layout';
import { CabinetFigure, DeckFigure } from './gate/CabinetDeckFigures';
import { ConsoleFigure, RunnerFigure } from './gate/RunnerConsoleFigures';

/**
 * The sign-in brand panel's figure: the four processes LightningPom is made of, drawn in one isometric
 * plane - the control plane with its session spokes to the managed fleet, the machine rack, the
 * independent build runner at its gantry and the operator's console.
 *
 * <p>The drawing is its own code. Each station owns a local geometry in `gate/layout`; this file only
 * carries it through the one transform that places it in the scene, so a re-proportioned figure moves
 * its outline, its link ports and its label together. The rings between the stations start and end at
 * points those silhouettes produced, so a line cannot end in mid-air or drift off the shape it joins.
 *
 * <p>The drawing speaks in line, not in colour: one plate for the paper the objects sit on, three
 * weights of stroke for the outline, the face edges and the fine detail, and rounded corners
 * everywhere. A single accent mark - the carrier - says which station is live.
 *
 * <p>A station lights up as the carrier reaches it - on a desktop that runs slowly on its own; hover or
 * focus takes over; `prefers-reduced-motion` and touch keep the still drawing.
 */

/** How long the carrier lingers at a station, as a share of the loop. */
const DWELL = 0.09;

/** Which station the carrier is standing at, if any. */
function stationAt(progress: number, arrivals: Record<StationId, number>): StationId | null {
  for (const station of STATIONS) {
    const start = arrivals[station];
    const end = start + DWELL;
    const inside =
      end <= 1 ? progress >= start && progress < end : progress >= start || progress < end - 1;
    if (inside) return station;
  }
  return null;
}

/** A scene coordinate as a share of the canvas, so an HTML label rides the same scale as the SVG. */
function percent(value: number, axis: number): string {
  return `${((value / axis) * 100).toFixed(3)}%`;
}

export function GateArt() {
  const [hovered, setHovered] = useState<StationId | null>(null);
  const [automatic, setAutomatic] = useState<StationId | null>(null);
  const active = hovered ?? automatic;

  useEffect(() => {
    const desktop = matchMedia('(min-width: 1024px)');
    const reduced = matchMedia('(prefers-reduced-motion: reduce)');
    let frame = 0;
    let start = 0;

    function tick(time: number) {
      if (start === 0) start = time;
      const progress = ((time - start) % 10000) / 10000;
      setAutomatic(stationAt(progress, ARRIVALS));
      frame = requestAnimationFrame(tick);
    }

    function sync() {
      cancelAnimationFrame(frame);
      start = 0;
      if (!document.hidden && desktop.matches && !reduced.matches) {
        frame = requestAnimationFrame(tick);
      } else {
        setAutomatic(null);
      }
    }

    sync();
    document.addEventListener('visibilitychange', sync);
    desktop.addEventListener('change', sync);
    reduced.addEventListener('change', sync);
    return () => {
      cancelAnimationFrame(frame);
      document.removeEventListener('visibilitychange', sync);
      desktop.removeEventListener('change', sync);
      reduced.removeEventListener('change', sync);
    };
  }, []);

  return (
    <div
      className="lp-gate-scene"
      role="img"
      aria-label={t('app.gateArt')}
      data-active-station={active ?? 'none'}
      onPointerLeave={() => setHovered(null)}
    >
      <svg
        className="lp-gate-art"
        viewBox={`0 0 ${SCENE.width} ${SCENE.height}`}
        aria-hidden="true"
        style={{ '--lp-carrier-path': `path("${CARRIER_PATH}")` } as CSSProperties}
      >
        <g className="lp-gate-links">
          {LEGS.map((leg) => (
            <path key={leg.name} d={polyline([leg.from, leg.to])} />
          ))}
        </g>
        <CabinetFigure
          active={active === 'machines'}
          onEnter={() => setHovered('machines')}
          onLeave={() => setHovered(null)}
        />
        <DeckFigure
          active={active === 'plane'}
          onEnter={() => setHovered('plane')}
          onLeave={() => setHovered(null)}
        />
        <RunnerFigure
          active={active === 'builds'}
          onEnter={() => setHovered('builds')}
          onLeave={() => setHovered(null)}
        />
        <ConsoleFigure
          active={active === 'console'}
          onEnter={() => setHovered('console')}
          onLeave={() => setHovered(null)}
        />
        {/* The carrier: a small chip riding the very path the links draw. */}
        <rect className="lp-gate-carrier" x={-7} y={-4.5} width={14} height={9} rx={2.5} />
      </svg>
      {STATIONS.map((station) => {
        const label = LABELS[station];
        return (
          <span
            key={station}
            className={`lp-gate-label lp-gate-label--${station}`}
            data-active={active === station}
            aria-hidden="true"
            style={
              {
                '--lp-label-x': percent(label.x, SCENE.width),
                '--lp-label-y': percent(label.y, SCENE.height),
              } as CSSProperties
            }
          >
            <span className="lp-gate-label-dot" />
            {t(LABEL_TEXT[station])}
          </span>
        );
      })}
    </div>
  );
}

const LEG_LENGTHS = LEGS.map((leg) => Math.hypot(leg.to.x - leg.from.x, leg.to.y - leg.from.y));
const LOOP_LENGTH = LEG_LENGTHS.reduce((sum, length) => sum + length, 0);

/** The share of the loop at which the carrier reaches each station, measured along the legs. */
const ARRIVALS: Record<StationId, number> = {
  console: 0,
  builds: (LEG_LENGTHS[0] ?? 0) / LOOP_LENGTH,
  machines: ((LEG_LENGTHS[0] ?? 0) + (LEG_LENGTHS[1] ?? 0)) / LOOP_LENGTH,
  plane:
    ((LEG_LENGTHS[0] ?? 0) +
      (LEG_LENGTHS[1] ?? 0) +
      (LEG_LENGTHS[2] ?? 0) +
      (LEG_LENGTHS[3] ?? 0)) /
    LOOP_LENGTH,
};

const CARRIER_PATH = polyline([
  ...STOPS.map((stop) => stop.point),
  STOPS[0]?.point ?? { x: 0, y: 0 },
]);

const LABEL_TEXT = {
  machines: 'app.station.machines',
  plane: 'app.station.plane',
  console: 'app.station.console',
  builds: 'app.station.builds',
} as const satisfies Record<StationId, string>;

/** The scene's geometry, exported so the test can hold the links and labels to the figures. */
export const GATE_SCENE_GEOMETRY = {
  scene: SCENE,
  stops: STOPS,
  legs: LEGS,
  arrivals: ARRIVALS,
  labels: LABELS,
  hulls: HULLS,
  centers: CENTERS,
  labelGap: LABEL_GAP,
  figures: { cabinet: CABINET, deck: DECK, runner: RUNNER, console: CONSOLE },
} as const;
