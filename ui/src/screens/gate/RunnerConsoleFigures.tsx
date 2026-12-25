// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { iso, placeTransform, polyline } from './iso';
import type { Box } from './iso';
import { CONSOLE, FIGURES, HITS, RUNNER } from './layout';
import { HitArea, faceEdges, silhouette, wallTransform } from './figurePrimitives';

/** The window's lines of code, and the prompt under them. */
const CODE_LINES = [
  { y: 28, width: 46 },
  { y: 35, width: 30 },
  { y: 42, width: 54 },
  { y: 49, width: 38 },
] as const;

export function RunnerFigure(props: { active: boolean; onEnter: () => void; onLeave: () => void }) {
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

export function ConsoleFigure(props: {
  active: boolean;
  onEnter: () => void;
  onLeave: () => void;
}) {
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
