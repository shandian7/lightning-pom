// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useEffect, useRef, useState } from 'react';
import type { GraphPoint } from '../graphModel';
import { clampZoom } from './geometry';

/** What the canvas needs from a wheel gesture; both the native DOM event and React's synthetic one fit. */
export type WheelGesture = { deltaY: number; preventDefault: () => void };

/** Canvas pan/zoom state and the native non-passive wheel listener that drives zoom. */
export function useGraphViewport() {
  const svgRef = useRef<SVGSVGElement>(null);
  const [zoom, setZoom] = useState(1);
  const [pan, setPan] = useState<GraphPoint>({ x: 0, y: 0 });

  const wheel = (event: WheelGesture) => {
    event.preventDefault();
    setZoom((value) => clampZoom(value - event.deltaY * 0.001));
  };

  // React attaches wheel listeners as passive at the root, so preventDefault() inside the synthetic
  // handler is ignored and the page scrolls while the canvas zooms. A native non-passive listener on the
  // SVG keeps the gesture single-purpose; the exported `wheel` stays the testable behavior.
  const wheelRef = useRef(wheel);
  wheelRef.current = wheel;
  useEffect(() => {
    const node = svgRef.current;
    if (node === null) return undefined;
    const onWheel = (event: globalThis.WheelEvent) => wheelRef.current(event);
    node.addEventListener('wheel', onWheel, { passive: false });
    return () => node.removeEventListener('wheel', onWheel);
  }, [svgRef]);

  const zoomBy = (delta: number) => setZoom((value) => clampZoom(value + delta));
  const resetView = () => {
    setZoom(1);
    setPan({ x: 0, y: 0 });
  };

  return { svgRef, zoom, setZoom, pan, setPan, wheel, zoomBy, resetView };
}
