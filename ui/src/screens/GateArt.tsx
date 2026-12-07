import { useEffect, useState, type CSSProperties } from 'react';
import { t } from '../i18n/i18n';
import {
  boxEdges,
  boxFaces,
  boxOutline,
  floorMatrix,
  groundCylinder,
  groundDisc,
  iso,
  placeTransform,
  polyline,
  polygon,
  roundPolygon,
  wallMatrix,
} from './gate/iso';
import type { Box, Point } from './gate/iso';
import {
  BLADES,
  CABINET,
  CENTERS,
  CONSOLE,
  DECK,
  DECK_CENTER,
  FIGURES,
  HITS,
  HULLS,
  LABEL_GAP,
  LABELS,
  LEGS,
  RUNNER,
  SATELLITES,
  SCENE,
  STATIONS,
  STOPS,
} from './gate/layout';
import type { StationId } from './gate/layout';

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

/** The corner radius every drawn object carries, in scene units. */
const CORNER = 3;

/** The drawing is authored around each figure's own origin; the scene transform carries it into place. */
const LOCAL: Point = { x: 0, y: 0 };

/** The window's lines of code, and the prompt under them. */
const CODE_LINES = [
  { y: 28, width: 46 },
  { y: 35, width: 30 },
  { y: 42, width: 54 },
  { y: 49, width: 38 },
] as const;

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

/** The rounded silhouette of a box, the way a drawn object is outlined. */
function silhouette(box: Box, radius: number = CORNER): string {
  return roundPolygon(boxOutline(box, LOCAL), radius);
}

/** The three edges a box's visible faces meet on. */
function faceEdges(box: Box): string {
  return boxEdges(box, LOCAL).internal;
}

/** The wall a shape stands on: the transform that draws it flat against the left-front plane. */
function wallTransform(depth: number, top: number): string {
  const anchor = iso(0, depth, top);
  return `translate(${anchor.x} ${anchor.y}) ${wallMatrix()}`;
}

function HitArea(props: { bounds: { x: number; y: number; width: number; height: number } }) {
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

function CabinetFigure(props: { active: boolean; onEnter: () => void; onLeave: () => void }) {
  const spec = FIGURES.machines;
  return (
    <g
      className="lp-gate-figure lp-gate-figure--machines"
      data-active={props.active}
      transform={placeTransform(spec.origin, spec.scale)}
      onPointerEnter={props.onEnter}
      onPointerLeave={props.onLeave}
    >
      <HitArea bounds={HITS.machines} />
      {/* The rack is a solid cabinet; its blades stand on the panel in front of it, each one overlapping
          the one behind it, and the fourth stands further out. */}
      <path className="lp-gate-plate" d={boxFaces(CABINET.box, LOCAL).top} />
      <path className="lp-gate-plate" d={boxFaces(CABINET.box, LOCAL).front} />
      <path className="lp-gate-plate" d={boxFaces(CABINET.box, LOCAL).side} />
      <path className="lp-gate-line lp-gate-outline" d={silhouette(CABINET.box)} />
      <path className="lp-gate-line" d={faceEdges(CABINET.box)} />
      {BLADES.map((blade) => (
        <g key={blade.index} className="lp-gate-blade" data-pulled={blade.pulled}>
          <path
            className="lp-gate-plate"
            d={polygon([
              iso(blade.x0, blade.back, blade.z1),
              iso(blade.x0 + blade.width, blade.back, blade.z1),
              iso(blade.x0 + blade.width, blade.front, blade.z1),
              iso(blade.x0, blade.front, blade.z1),
            ])}
          />
          <g transform={wallTransform(blade.front, CABINET.box.z1)}>
            <rect
              className="lp-gate-plate"
              x={blade.x0}
              y={CABINET.box.z1 - blade.z1}
              width={blade.width}
              height={blade.z1 - blade.z0}
              rx={2}
            />
          </g>
          {[0, 1, 2].map((step) => {
            const hole = iso(blade.x0 + 2.4 + step * 1.8, blade.front, blade.z1 - 8);
            return <circle key={step} className="lp-gate-dot" cx={hole.x} cy={hole.y} r={0.9} />;
          })}
        </g>
      ))}
    </g>
  );
}

function DeckFigure(props: { active: boolean; onEnter: () => void; onLeave: () => void }) {
  const spec = FIGURES.plane;
  const drum = groundCylinder(
    DECK_CENTER.x,
    DECK_CENTER.y,
    DECK.hub.radius,
    DECK.hub.height,
    LOCAL,
  );
  const store = groundCylinder(
    DECK_CENTER.x,
    DECK_CENTER.y - DECK.store.distance,
    DECK.store.radius,
    DECK.store.height,
    LOCAL,
  );
  const rim = groundDisc(DECK.floor.x1 / 2 - 2);
  /** The deck's rim ticks, just inside the edge: the fine detail that says it is an instrument. */
  const ticks = Array.from({ length: DECK.ticks }, (_unused, index) => {
    const angle = (index * 2 * Math.PI) / DECK.ticks;
    const inner = DECK.floor.x1 / 2 - 8;
    const outer = DECK.floor.x1 / 2 - 2;
    return polyline([
      iso(DECK_CENTER.x + inner * Math.cos(angle), DECK_CENTER.y + inner * Math.sin(angle), 0),
      iso(DECK_CENTER.x + outer * Math.cos(angle), DECK_CENTER.y + outer * Math.sin(angle), 0),
    ]);
  });
  /** The spokes from the hub out to the fleet it holds a session with. */
  const spokes = SATELLITES.map((satellite) =>
    polyline([
      iso(DECK_CENTER.x, DECK_CENTER.y, DECK.hub.height),
      iso(satellite.x, satellite.y, DECK.satellite.height),
    ]),
  );
  return (
    <g
      className="lp-gate-figure lp-gate-figure--plane"
      data-active={props.active}
      transform={placeTransform(spec.origin, spec.scale)}
      onPointerEnter={props.onEnter}
      onPointerLeave={props.onLeave}
    >
      <HitArea bounds={HITS.plane} />
      <g className="lp-gate-deck" transform={floorMatrix()}>
        <rect
          className="lp-gate-plate"
          x={DECK.floor.x0}
          y={DECK.floor.y0}
          width={DECK.floor.x1 - DECK.floor.x0}
          height={DECK.floor.y1 - DECK.floor.y0}
          rx={14}
        />
      </g>
      {ticks.map((tick) => (
        <path key={tick} className="lp-gate-line lp-gate-line--faint" d={tick} />
      ))}
      {spokes.map((spoke) => (
        <path key={spoke} className="lp-gate-spoke" d={spoke} />
      ))}
      {/* The hub at the centre: its base, its two silhouette lines and its top. */}
      <ellipse
        className="lp-gate-plate"
        cx={drum.base.cx}
        cy={drum.base.cy}
        rx={drum.base.rx}
        ry={drum.base.ry}
      />
      <path className="lp-gate-line" d={drum.sides} />
      <ellipse
        className="lp-gate-plate"
        cx={drum.top.cx}
        cy={drum.top.cy}
        rx={drum.top.rx}
        ry={drum.top.ry}
      />
      <circle className="lp-gate-dot" cx={drum.top.cx} cy={drum.top.cy} r={2.4} />
      {/* The store the hub keeps its state in. */}
      <ellipse
        className="lp-gate-plate"
        cx={store.base.cx}
        cy={store.base.cy}
        rx={store.base.rx}
        ry={store.base.ry}
      />
      <path className="lp-gate-line" d={store.sides} />
      <ellipse
        className="lp-gate-plate"
        cx={store.top.cx}
        cy={store.top.cy}
        rx={store.top.rx}
        ry={store.top.ry}
      />
      {SATELLITES.map((satellite) => (
        <g key={`${satellite.x}-${satellite.y}`} className="lp-gate-satellite">
          <path className="lp-gate-plate" d={silhouette(satellite.box, 2)} />
          <path className="lp-gate-line" d={faceEdges(satellite.box)} />
        </g>
      ))}
      <ellipse
        className="lp-gate-line lp-gate-line--faint"
        cx={LOCAL.x}
        cy={DECK.floor.y1 / 2}
        rx={rim.rx}
        ry={rim.ry}
      />
    </g>
  );
}

function RunnerFigure(props: { active: boolean; onEnter: () => void; onLeave: () => void }) {
  const spec = FIGURES.builds;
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
  const cable = polyline([
    iso(RUNNER.hook.x, mast.width / 2, arm.z0),
    iso(RUNNER.hook.x, mast.width / 2, RUNNER.hook.drop),
  ]);
  const hook = iso(RUNNER.hook.x, mast.width / 2, RUNNER.hook.drop);
  return (
    <g
      className="lp-gate-figure lp-gate-figure--builds"
      data-active={props.active}
      transform={placeTransform(spec.origin, spec.scale)}
      onPointerEnter={props.onEnter}
      onPointerLeave={props.onLeave}
    >
      <HitArea bounds={HITS.builds} />
      <path className="lp-gate-plate" d={silhouette(RUNNER.pad, 2)} />
      {legs.map((leg) => (
        <path key={leg.x0} className="lp-gate-plate" d={silhouette(leg, 1.5)} />
      ))}
      <path className="lp-gate-plate" d={silhouette(arm, 1.5)} />
      {RUNNER.crates.map((crate) => (
        <g key={crate.z0} className="lp-gate-crate">
          <path className="lp-gate-plate" d={silhouette(crate, 2)} />
          <path className="lp-gate-line" d={faceEdges(crate)} />
        </g>
      ))}
      <path className="lp-gate-line" d={cable} />
      <circle className="lp-gate-dot" cx={hook.x} cy={hook.y} r={1.8} />
      <path className="lp-gate-plate" d={silhouette(RUNNER.hanging, 2)} />
      <path className="lp-gate-line" d={faceEdges(RUNNER.hanging)} />
    </g>
  );
}

function ConsoleFigure(props: { active: boolean; onEnter: () => void; onLeave: () => void }) {
  const spec = FIGURES.console;
  const transform = wallTransform(CONSOLE.panel.depth, CONSOLE.panel.height);
  return (
    <g
      className="lp-gate-figure lp-gate-figure--console"
      data-active={props.active}
      transform={placeTransform(spec.origin, spec.scale)}
      onPointerEnter={props.onEnter}
      onPointerLeave={props.onLeave}
    >
      <HitArea bounds={HITS.console} />
      <g className="lp-gate-console" transform={transform}>
        <rect
          className="lp-gate-plate"
          x={0}
          y={0}
          width={CONSOLE.panel.width}
          height={CONSOLE.panel.height}
          rx={8}
        />
        <rect
          className="lp-gate-line lp-gate-line--faint"
          x={9}
          y={19}
          width={CONSOLE.panel.width - 18}
          height={44}
          rx={4}
        />
        <path
          className="lp-gate-line lp-gate-line--faint"
          d={`M 9 16 H ${CONSOLE.panel.width - 9}`}
        />
        <circle className="lp-gate-dot" cx={14} cy={8.5} r={2.1} />
        <circle className="lp-gate-dot" cx={23} cy={8.5} r={2.1} />
        <circle className="lp-gate-dot" cx={32} cy={8.5} r={2.1} />
        <path className="lp-gate-line lp-gate-line--faint" d="M 22 19 V 63" />
        {CODE_LINES.map((line) => (
          <path key={line.y} className="lp-gate-code" d={`M 27 ${line.y} H ${27 + line.width}`} />
        ))}
        <path className="lp-gate-caret" d="M 27 54 V 60" />
      </g>
    </g>
  );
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
