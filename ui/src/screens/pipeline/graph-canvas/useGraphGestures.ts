// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useRef, useState, type PointerEvent as ReactPointerEvent } from 'react';
import type { GraphPoint } from '../graphModel';
import { clampZoom, nodesInSelectionBox, panScale, toGraphPoint, type BoxState } from './geometry';
import {
  dragSelection,
  draggedPositions,
  pannedOrigin,
  pinchDistance,
  pinchMidpoint,
  selectionForClick,
  startPinch,
  twoTouches,
  type DragState,
  type PanState,
  type PinchState,
} from './graphGestureMath';
import type { CanvasNode } from './types';
import { useGestureEscape } from './useGestureEscape';
import { useGraphFrameScheduler, type PendingFrame } from './useGraphFrameScheduler';
import { useGraphNodeProjection } from './useGraphNodeProjection';
import { useGraphViewport, type WheelGesture } from './useGraphViewport';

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
  const { svgRef, zoom, setZoom, pan, setPan, wheel, zoomBy, resetView } = useGraphViewport();
  const dragRef = useRef<DragState | null>(null);
  const panRef = useRef<PanState | null>(null);
  // Touch is a first-class input: one finger pans, two fingers pinch-zoom and pan together. Without
  // this map a finger drag drew a selection box, which is a mouse gesture.
  const touches = useRef(new Map<number, GraphPoint>());
  const pinchRef = useRef<PinchState | null>(null);
  const [preview, setPreview] = useState<Record<string, GraphPoint>>({});
  const [selectionBox, setSelectionBox] = useState<BoxState | null>(null);
  const [connectFrom, setConnectFrom] = useState<string | null>(null);
  const selectionBoxRef = useRef<BoxState | null>(null);

  const applyFrame = useCallback(
    (next: PendingFrame) => {
      if (next.preview !== undefined) setPreview(next.preview);
      if (next.pan !== undefined) setPan(next.pan);
      if (next.selectionBox !== undefined) {
        selectionBoxRef.current = next.selectionBox;
        setSelectionBox(next.selectionBox);
      }
    },
    [setPan],
  );
  const {
    pending: pendingFrame,
    schedule: scheduleFrame,
    flush: flushFrame,
  } = useGraphFrameScheduler(applyFrame);

  const { previewNodes, visibleNodes, displayNode } = useGraphNodeProjection(props.nodes, preview);

  useGestureEscape({
    connectFrom,
    onCancelConnect: () => setConnectFrom(null),
    onCancelDrag: () => {
      if (dragRef.current === null) return;
      dragRef.current = null;
      setPreview({});
    },
    onCancelSelection: () => {
      if (selectionBoxRef.current === null) return;
      selectionBoxRef.current = null;
      setSelectionBox(null);
    },
  });

  const selectNode = (id: string, additive: boolean) => {
    props.onSelect?.(selectionForClick(props.selected, id, additive));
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
    const ids = dragSelection(props.selected, id, event.shiftKey);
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
        const pair = twoTouches(touches.current);
        if (pair !== null) {
          pinchRef.current = startPinch(pair, zoom, pan);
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
      const pair = twoTouches(touches.current);
      if (pair !== null) {
        const nextZoom = clampZoom(pinch.zoom * (pinchDistance(...pair) / pinch.distance));
        setZoom(nextZoom);
        const scale = panScale(svgRef.current?.clientWidth ?? 0, nextZoom);
        pendingFrame.current.pan = pannedOrigin(
          pinch.pan,
          pinch.mid,
          pinchMidpoint(...pair),
          scale,
        );
        scheduleFrame();
        return;
      }
    }
    if (panRef.current) {
      const scale = panScale(svgRef.current?.clientWidth ?? 0, zoom);
      pendingFrame.current.pan = pannedOrigin(
        panRef.current.origin,
        panRef.current.start,
        { x: event.clientX, y: event.clientY },
        scale,
      );
      scheduleFrame();
      return;
    }
    const point = toGraphPoint(svgRef.current, event.clientX, event.clientY);
    if (dragRef.current) {
      const dx = point.x - dragRef.current.start.x;
      const dy = point.y - dragRef.current.start.y;
      const positions = draggedPositions(dragRef.current.origins, dx, dy);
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
