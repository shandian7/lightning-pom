// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type PointerEvent as ReactPointerEvent,
} from 'react';
import type { GraphPoint } from '../graphModel';
import { clampZoom, nodesInSelectionBox, panScale, toGraphPoint, type BoxState } from './geometry';
import type { CanvasNode } from './types';

type DragState = {
  start: GraphPoint;
  origins: Map<string, GraphPoint>;
  positions: Map<string, GraphPoint>;
};

type PanState = {
  start: GraphPoint;
  origin: GraphPoint;
};

type PinchState = {
  distance: number;
  zoom: number;
  mid: GraphPoint;
  pan: GraphPoint;
};

type PendingFrame = {
  preview?: Record<string, GraphPoint>;
  pan?: GraphPoint;
  selectionBox?: BoxState | null;
};

/** What the canvas needs from a wheel gesture; both the native DOM event and React's synthetic one fit. */
type WheelGesture = { deltaY: number; preventDefault: () => void };

export type GraphGestureHandlers = {
  beginNodeDrag: (event: ReactPointerEvent<SVGGElement>, id: string) => void;
  beginBackground: (event: ReactPointerEvent<SVGSVGElement>) => void;
  move: (event: ReactPointerEvent<SVGSVGElement>) => void;
  end: (event: ReactPointerEvent<SVGSVGElement>) => void;
  wheel: (event: WheelGesture) => void;
};

/**
 * Owns the canvas's imperative pointer geometry and transient interaction state. Node selection and
 * persisted moves are emitted through callbacks; rendering and graph semantics stay in the canvas.
 */
export function useGraphGestures(props: {
  nodes: CanvasNode[];
  selected: Set<string>;
  readOnly?: boolean | undefined;
  onSelect?: ((ids: string[]) => void) | undefined;
  onMove?: ((positions: Record<string, GraphPoint>) => void) | undefined;
  onConnect?: ((from: string, to: string) => void) | undefined;
}) {
  const svgRef = useRef<SVGSVGElement>(null);
  const dragRef = useRef<DragState | null>(null);
  const panRef = useRef<PanState | null>(null);
  // Touch is a first-class input: one finger pans, two fingers pinch-zoom and pan together. Without
  // this map a finger drag drew a selection box, which is a mouse gesture.
  const touches = useRef(new Map<number, GraphPoint>());
  const pinchRef = useRef<PinchState | null>(null);
  const [preview, setPreview] = useState<Record<string, GraphPoint>>({});
  const [selectionBox, setSelectionBox] = useState<BoxState | null>(null);
  const [connectFrom, setConnectFrom] = useState<string | null>(null);
  const [zoom, setZoom] = useState(1);
  const [pan, setPan] = useState<GraphPoint>({ x: 0, y: 0 });
  const selectionBoxRef = useRef<BoxState | null>(null);
  const frameRef = useRef<number | null>(null);
  const pendingFrame = useRef<PendingFrame>({});

  const nodeById = useMemo(
    () => new Map(props.nodes.map((node) => [node.id, node])),
    [props.nodes],
  );
  const previewNodes = useMemo(() => {
    const moved = new Map<string, CanvasNode>();
    for (const [id, position] of Object.entries(preview)) {
      const node = nodeById.get(id);
      if (node) moved.set(id, { ...node, ...position });
    }
    return moved;
  }, [nodeById, preview]);
  const visibleNodes = useMemo(
    () => props.nodes.map((base) => previewNodes.get(base.id) ?? base),
    [props.nodes, previewNodes],
  );
  const displayNode = useCallback(
    (id: string) => previewNodes.get(id) ?? nodeById.get(id),
    [nodeById, previewNodes],
  );

  const flushFrame = useCallback(() => {
    if (frameRef.current !== null) {
      window.cancelAnimationFrame(frameRef.current);
      frameRef.current = null;
    }
    const next = pendingFrame.current;
    pendingFrame.current = {};
    if (next.preview !== undefined) setPreview(next.preview);
    if (next.pan !== undefined) setPan(next.pan);
    if (next.selectionBox !== undefined) {
      selectionBoxRef.current = next.selectionBox;
      setSelectionBox(next.selectionBox);
    }
  }, []);

  const scheduleFrame = useCallback(() => {
    if (frameRef.current !== null) return;
    frameRef.current = window.requestAnimationFrame(() => {
      frameRef.current = null;
      const next = pendingFrame.current;
      pendingFrame.current = {};
      if (next.preview !== undefined) setPreview(next.preview);
      if (next.pan !== undefined) setPan(next.pan);
      if (next.selectionBox !== undefined) {
        selectionBoxRef.current = next.selectionBox;
        setSelectionBox(next.selectionBox);
      }
    });
  }, []);

  useEffect(
    () => () => {
      if (frameRef.current !== null) window.cancelAnimationFrame(frameRef.current);
    },
    [],
  );

  // A connection mode with no way out but clicking a node is a trap: Esc is the first key operators
  // try, and it used to do nothing here.
  useEffect(() => {
    if (connectFrom === null) return undefined;
    const cancel = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setConnectFrom(null);
    };
    window.addEventListener('keydown', cancel);
    return () => window.removeEventListener('keydown', cancel);
  }, [connectFrom]);

  // The same escape hatch for the other two in-flight gestures: a half-drawn selection box or a node
  // drag has no cancel path, so a mis-press committed on pointer-up and left no undo entry behind.
  useEffect(() => {
    const cancel = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return;
      if (dragRef.current !== null) {
        dragRef.current = null;
        setPreview({});
      }
      if (selectionBoxRef.current !== null) {
        selectionBoxRef.current = null;
        setSelectionBox(null);
      }
    };
    window.addEventListener('keydown', cancel);
    return () => window.removeEventListener('keydown', cancel);
  }, []);

  const selectNode = (id: string, additive: boolean) => {
    if (!props.onSelect) return;
    if (!additive) return props.onSelect([id]);
    props.onSelect(
      props.selected.has(id)
        ? [...props.selected].filter((key) => key !== id)
        : [...props.selected, id],
    );
  };

  const completeConnect = (from: string, to: string) => {
    if (from !== to) props.onConnect?.(from, to);
    setConnectFrom(null);
  };

  const beginNodeDrag = (event: ReactPointerEvent<SVGGElement>, id: string) => {
    event.stopPropagation();
    if (props.readOnly) return selectNode(id, event.shiftKey);
    if (connectFrom) {
      completeConnect(connectFrom, id);
      return;
    }
    const ids = event.shiftKey
      ? [...new Set([...props.selected, id])]
      : props.selected.has(id)
        ? [...props.selected]
        : [id];
    props.onSelect?.(ids);
    const origins = new Map<string, GraphPoint>();
    for (const key of ids) {
      const node = displayNode(key);
      if (node) origins.set(key, { x: node.x, y: node.y });
    }
    dragRef.current = {
      start: toGraphPoint(svgRef.current, event.clientX, event.clientY),
      origins,
      positions: new Map(origins),
    };
    event.currentTarget.setPointerCapture?.(event.pointerId);
  };

  const beginBackground = (event: ReactPointerEvent<SVGSVGElement>) => {
    if (event.pointerType === 'touch') {
      event.currentTarget.setPointerCapture?.(event.pointerId);
      touches.current.set(event.pointerId, { x: event.clientX, y: event.clientY });
      if (touches.current.size === 1) {
        panRef.current = { start: { x: event.clientX, y: event.clientY }, origin: pan };
        pinchRef.current = null;
      } else if (touches.current.size === 2) {
        const [first, second] = [...touches.current.values()];
        if (first !== undefined && second !== undefined) {
          pinchRef.current = {
            distance: Math.max(1, Math.hypot(first.x - second.x, first.y - second.y)),
            zoom,
            mid: { x: (first.x + second.x) / 2, y: (first.y + second.y) / 2 },
            pan,
          };
          panRef.current = null;
        }
      }
      return;
    }
    if (event.button === 1) {
      panRef.current = { start: { x: event.clientX, y: event.clientY }, origin: pan };
      event.currentTarget.setPointerCapture?.(event.pointerId);
      return;
    }
    if (event.button !== 0 || props.readOnly) return;
    const start = toGraphPoint(svgRef.current, event.clientX, event.clientY);
    selectionBoxRef.current = { start, current: start };
    setSelectionBox(selectionBoxRef.current);
    if (!event.shiftKey) props.onSelect?.([]);
    event.currentTarget.setPointerCapture?.(event.pointerId);
  };

  const move = (event: ReactPointerEvent<SVGSVGElement>) => {
    if (event.pointerType === 'touch' && touches.current.has(event.pointerId)) {
      touches.current.set(event.pointerId, { x: event.clientX, y: event.clientY });
    }
    const pinch = pinchRef.current;
    if (pinch !== null && touches.current.size >= 2) {
      const [first, second] = [...touches.current.values()];
      if (first !== undefined && second !== undefined) {
        const distance = Math.max(1, Math.hypot(first.x - second.x, first.y - second.y));
        const mid = { x: (first.x + second.x) / 2, y: (first.y + second.y) / 2 };
        const nextZoom = clampZoom(pinch.zoom * (distance / pinch.distance));
        setZoom(nextZoom);
        const scale = panScale(svgRef.current?.clientWidth ?? 0, nextZoom);
        pendingFrame.current.pan = {
          x: pinch.pan.x - (mid.x - pinch.mid.x) * scale,
          y: pinch.pan.y - (mid.y - pinch.mid.y) * scale,
        };
        scheduleFrame();
        return;
      }
    }
    if (panRef.current) {
      const scale = panScale(svgRef.current?.clientWidth ?? 0, zoom);
      pendingFrame.current.pan = {
        x: panRef.current.origin.x - (event.clientX - panRef.current.start.x) * scale,
        y: panRef.current.origin.y - (event.clientY - panRef.current.start.y) * scale,
      };
      scheduleFrame();
      return;
    }
    const point = toGraphPoint(svgRef.current, event.clientX, event.clientY);
    if (dragRef.current) {
      const dx = point.x - dragRef.current.start.x;
      const dy = point.y - dragRef.current.start.y;
      const positions = new Map<string, GraphPoint>();
      for (const [id, origin] of dragRef.current.origins) {
        positions.set(id, { x: Math.max(0, origin.x + dx), y: Math.max(0, origin.y + dy) });
      }
      dragRef.current.positions = positions;
      pendingFrame.current.preview = Object.fromEntries(positions);
      scheduleFrame();
      return;
    }
    if (selectionBoxRef.current !== null) {
      const next = { ...selectionBoxRef.current, current: point };
      selectionBoxRef.current = next;
      pendingFrame.current.selectionBox = next;
      scheduleFrame();
    }
  };

  const end = (event: ReactPointerEvent<SVGSVGElement>) => {
    flushFrame();
    if (dragRef.current) {
      props.onMove?.(Object.fromEntries(dragRef.current.positions));
      dragRef.current = null;
      setPreview({});
    }
    if (selectionBoxRef.current) {
      const box = selectionBoxRef.current;
      const ids = nodesInSelectionBox(props.nodes, (node) => preview[node.id] ?? node, box);
      props.onSelect?.(event.shiftKey ? [...new Set([...props.selected, ...ids])] : ids);
      selectionBoxRef.current = null;
      setSelectionBox(null);
    }
    if (event.pointerType === 'touch') {
      touches.current.delete(event.pointerId);
      if (touches.current.size < 2) pinchRef.current = null;
      if (touches.current.size === 1) {
        // Lifting one finger of a pinch leaves the other one panning instead of dead until re-pressed.
        const only = [...touches.current.values()][0];
        if (only !== undefined) panRef.current = { start: only, origin: pan };
      } else if (touches.current.size === 0) {
        panRef.current = null;
      }
      return;
    }
    panRef.current = null;
  };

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

  return {
    svgRef,
    preview,
    previewNodes,
    visibleNodes,
    displayNode,
    selectionBox,
    connectFrom,
    zoom,
    pan,
    selectNode,
    beginNodeDrag,
    beginBackground,
    move,
    end,
    wheel,
    zoomBy,
    resetView,
    startConnect: setConnectFrom,
    completeConnect,
    cancelConnect: () => setConnectFrom(null),
  };
}
