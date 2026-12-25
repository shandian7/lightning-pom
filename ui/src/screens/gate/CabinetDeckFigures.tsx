// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import {
  boxFaces,
  floorMatrix,
  groundCylinder,
  groundDisc,
  iso,
  placeTransform,
  polyline,
  polygon,
} from './iso';
import { BLADES, CABINET, DECK, DECK_CENTER, FIGURES, HITS, SATELLITES } from './layout';
import { HitArea, LOCAL, faceEdges, silhouette, wallTransform } from './figurePrimitives';

export function CabinetFigure(props: {
  active: boolean;
  onEnter: () => void;
  onLeave: () => void;
}) {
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

export function DeckFigure(props: { active: boolean; onEnter: () => void; onLeave: () => void }) {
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
