// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useEffect, useRef, useSyncExternalStore, type PointerEvent, type RefObject } from 'react';
import { boxFaces, groundDisc, iso, place, polyline } from './gate/iso';

/**
 * The reveal layer is a second copy of the whole sheet, so it is only mounted where it can be seen: the
 * same condition the stylesheet states for the reveal layer. Everywhere else the surface keeps the washed
 * copy alone instead of paying for a second SVG and a second turntable that no pointer will ever uncover.
 */
const REVEAL_QUERY =
  '(hover: hover) and (pointer: fine) and (prefers-reduced-motion: no-preference)';

function useRevealWanted(): boolean {
  return useSyncExternalStore(
    (onChange) => {
      const query = window.matchMedia(REVEAL_QUERY);
      query.addEventListener('change', onChange);
      return () => query.removeEventListener('change', onChange);
    },
    () => window.matchMedia(REVEAL_QUERY).matches,
    () => false,
  );
}

/**
 * The console's own instrument, drawn in the same projection as the panel's scene: a ground disc with a
 * rim, a ring of ticks and a few blocks standing on it. The blocks are ordered by their depth, so the
 * near ones cover the far ones and the disc reads as a solid platform rather than a flat oval.
 */
const TURNTABLE = {
  radius: 110,
  thickness: 12,
  ticks: 24,
  origin: { x: 200, y: 160 },
  blocks: [
    { name: 'west', x: -44, y: -20, width: 26, depth: 18, height: 34 },
    { name: 'north', x: 16, y: -46, width: 22, depth: 22, height: 20 },
    { name: 'east', x: 54, y: 4, width: 18, depth: 18, height: 44 },
    { name: 'south', x: -6, y: 40, width: 30, depth: 20, height: 14 },
    { name: 'south-east', x: 40, y: 44, width: 20, depth: 20, height: 26 },
    { name: 'south-west', x: -62, y: 38, width: 22, depth: 22, height: 28 },
  ],
} as const;

const TURNTABLE_TICKS = Array.from({ length: TURNTABLE.ticks }, (_unused, index) => {
  const angle = (index * 2 * Math.PI) / TURNTABLE.ticks;
  const inner = TURNTABLE.radius - 10;
  return polyline([
    place(iso(inner * Math.cos(angle), inner * Math.sin(angle), 0), TURNTABLE.origin),
    place(
      iso(TURNTABLE.radius * Math.cos(angle), TURNTABLE.radius * Math.sin(angle), 0),
      TURNTABLE.origin,
    ),
  ]);
});

const TURNTABLE_BLOCKS = TURNTABLE.blocks
  .map((block) => ({
    name: block.name,
    box: {
      x0: block.x - block.width / 2,
      x1: block.x + block.width / 2,
      y0: block.y - block.depth / 2,
      y1: block.y + block.depth / 2,
      z0: 0,
      z1: block.height,
    },
    depth: block.x + block.y,
  }))
  .sort((a, b) => a.depth - b.depth);

function Turntable() {
  const disc = groundDisc(TURNTABLE.radius);
  return (
    <svg className="lp-gate-turntable" viewBox="0 0 400 320" aria-hidden="true">
      {/* The rim first: the near face of the disc, then the top surface over it. */}
      <ellipse
        className="lp-gate-plate"
        cx={TURNTABLE.origin.x}
        cy={TURNTABLE.origin.y + TURNTABLE.thickness}
        rx={disc.rx}
        ry={disc.ry}
      />
      <ellipse
        className="lp-gate-plate"
        cx={TURNTABLE.origin.x}
        cy={TURNTABLE.origin.y}
        rx={disc.rx}
        ry={disc.ry}
      />
      <g className="lp-gate-ticks">
        {TURNTABLE_TICKS.map((tick) => (
          <path key={tick} d={tick} />
        ))}
      </g>
      {TURNTABLE_BLOCKS.map((block) => {
        const faces = boxFaces(block.box, TURNTABLE.origin);
        return (
          <g key={block.name}>
            <path className="lp-gate-plate" d={faces.top} />
            <path className="lp-gate-line" d={faces.front} />
            <path className="lp-gate-line" d={faces.side} />
          </g>
        );
      })}
    </svg>
  );
}

/**
 * Binds the gate surface to the pointer-reveal backdrop. Kept beside `GateBackdrop` because both halves
 * share the one rAF-throttled mask write; the handlers go on the content element (the panel is its
 * descendant, so moving across the card bubbles here too, exactly as PigX binds its whole auth stage).
 */
export function useGateSpotlight() {
  const revealRef = useRef<HTMLDivElement>(null);
  const frameRef = useRef<number | null>(null);
  const pointerRef = useRef({ x: 0, y: 0 });

  useEffect(() => {
    return () => {
      if (frameRef.current !== null) cancelAnimationFrame(frameRef.current);
    };
  }, []);

  const onPointerMove = (event: PointerEvent<HTMLElement>) => {
    if (event.pointerType !== 'mouse' || revealRef.current === null) return;
    const bounds = event.currentTarget.getBoundingClientRect();
    pointerRef.current = { x: event.clientX - bounds.left, y: event.clientY - bounds.top };
    if (frameRef.current !== null) return;
    frameRef.current = requestAnimationFrame(() => {
      frameRef.current = null;
      const layer = revealRef.current;
      if (layer === null) return;
      const { x, y } = pointerRef.current;
      layer.style.maskImage = `radial-gradient(circle 380px at ${x}px ${y}px, black 0%, transparent 70%)`;
      layer.dataset.active = 'true';
    });
  };

  const onPointerLeave = () => {
    if (frameRef.current !== null) {
      cancelAnimationFrame(frameRef.current);
      frameRef.current = null;
    }
    revealRef.current?.removeAttribute('data-active');
  };

  return { revealRef, onPointerMove, onPointerLeave };
}

/**
 * The signed-out surface's background: an orbital chart - concentric and eccentric rings, axes and
 * nodes spread over the whole viewport - with a drawn turntable at the centre, the console's own
 * instrument in isometric line work. A soft blurred wash sits under everything; a second, identical
 * copy is what the pointer-carried spotlight reveals (PigX's mouse-reveal backdrop). The artwork is
 * still geometry, so the reduced-motion and touch passes keep the washed copy alone.
 */
export function GateBackdrop({ revealRef }: { revealRef: RefObject<HTMLDivElement | null> }) {
  const wantsReveal = useRevealWanted();
  const sheet = (
    <>
      <svg
        className="lp-gate-orbitmap"
        viewBox="0 0 1440 900"
        preserveAspectRatio="xMidYMid slice"
        aria-hidden="true"
      >
        <g className="lp-gate-chart-line" strokeWidth="1">
          {/* The main system, centred behind the panel. */}
          <circle cx="720" cy="480" r="120" strokeDasharray="3 8" opacity="0.6" />
          <circle cx="720" cy="480" r="250" />
          <circle cx="720" cy="480" r="370" strokeDasharray="3 8" opacity="0.7" />
          <circle cx="720" cy="480" r="500" strokeDasharray="3 8" opacity="0.45" />
          <circle cx="720" cy="480" r="660" strokeDasharray="2 10" opacity="0.3" />
          <circle cx="720" cy="480" r="780" opacity="0.18" />
          {/* Two eccentric bodies, top-left and bottom-right, so the corners carry the chart too. */}
          <circle cx="170" cy="190" r="150" strokeDasharray="3 8" opacity="0.6" />
          <circle cx="170" cy="190" r="235" strokeDasharray="2 10" opacity="0.35" />
          <circle cx="1280" cy="720" r="170" strokeDasharray="3 8" opacity="0.6" />
          <circle cx="1280" cy="720" r="255" strokeDasharray="2 10" opacity="0.35" />
          {/* Bodies at the edge midpoints: their rings land in the margins beside the panel. */}
          <circle cx="120" cy="480" r="95" strokeDasharray="3 8" opacity="0.55" />
          <circle cx="1330" cy="400" r="110" strokeDasharray="3 8" opacity="0.55" />
          <circle cx="720" cy="60" r="85" strokeDasharray="3 8" opacity="0.45" />
          {/* Axes through the main body. */}
          <path d="M 720 -20 V 980" strokeDasharray="2 9" opacity="0.5" />
          <path d="M -20 480 H 1500" strokeDasharray="2 9" opacity="0.5" />
          <path d="M 240 940 L 1240 40" strokeDasharray="2 9" opacity="0.3" />
        </g>
        <g className="lp-gate-chart-node">
          <circle cx="720" cy="480" r="3" />
          <circle cx="170" cy="190" r="3" />
          <circle cx="1280" cy="720" r="3" />
          <circle cx="120" cy="480" r="2.5" />
          <circle cx="1330" cy="400" r="2.5" />
          <circle cx="720" cy="60" r="2.5" />
          <circle cx="970" cy="480" r="2" />
          <circle cx="470" cy="480" r="2" />
          <circle cx="720" cy="110" r="2" />
          <circle cx="720" cy="850" r="2" />
          <circle cx="340" cy="94" r="2" />
          <circle cx="1120" cy="846" r="2" />
          <circle cx="840" cy="230" r="2" />
          <circle cx="560" cy="740" r="2" />
        </g>
      </svg>
      <div className="lp-gate-backdrop-figure">
        <Turntable />
      </div>
    </>
  );

  return (
    <div className="lp-gate-backdrop" aria-hidden="true">
      <div className="lp-gate-backdrop-layer lp-gate-backdrop-soft">{sheet}</div>
      {wantsReveal ? (
        <div ref={revealRef} className="lp-gate-backdrop-layer lp-gate-backdrop-reveal">
          {sheet}
        </div>
      ) : null}
    </div>
  );
}
