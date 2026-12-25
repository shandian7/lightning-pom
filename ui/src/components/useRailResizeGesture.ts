// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useRef, type KeyboardEvent, type PointerEvent } from 'react';
import {
  RAIL_DEFAULT_WIDTH,
  RAIL_MAX_WIDTH,
  RAIL_MIN_WIDTH,
  clampRailWidth,
  useRailWidth,
} from '../hooks/useRailWidth';

type RailRect = { left: number; top: number; height: number };

const RAIL_KEYBOARD_STEP = 16;

/** Pointer, keyboard and guide-line gesture of the resizable rail, kept out of its markup. */
export function useRailResizeGesture(compact: boolean) {
  const { width: railWidth, dragging, setDragging, commit } = useRailWidth();
  const railRef = useRef<HTMLDivElement>(null);
  const railHandleRef = useRef<HTMLHRElement>(null);
  const guideRef = useRef<HTMLDivElement>(null);
  const guideBadgeRef = useRef<HTMLSpanElement>(null);
  const railRect = useRef<RailRect | null>(null);
  const liveRailWidth = useRef(railWidth);
  const railDrag = useRef<{ startX: number } | null>(null);
  const railFrame = useRef<number | null>(null);
  const pendingWidth = useRef<number | null>(null);

  /** Move the guide with a composited transform; the rail itself stays where it is. */
  const paintGuide = useCallback((width: number) => {
    const rect = railRect.current;
    const guide = guideRef.current;
    if (rect === null || guide === null) {
      return;
    }
    guide.style.transform = `translate3d(${rect.left + width}px, ${rect.top}px, 0)`;
    if (guideBadgeRef.current !== null) {
      guideBadgeRef.current.textContent = `${width} px`;
    }
    railHandleRef.current?.setAttribute('aria-valuenow', String(width));
  }, []);

  /** One guide paint per animation frame, even when a high-frequency pointer sends several moves in one. */
  const paintPending = useCallback(() => {
    railFrame.current = null;
    const width = pendingWidth.current;
    if (width !== null) {
      paintGuide(width);
    }
  }, [paintGuide]);

  const hideGuide = useCallback(() => {
    if (railFrame.current !== null) {
      cancelAnimationFrame(railFrame.current);
      railFrame.current = null;
    }
    pendingWidth.current = null;
    if (guideRef.current !== null) {
      guideRef.current.style.opacity = '0';
    }
  }, []);

  useEffect(
    () => () => {
      if (railFrame.current !== null) {
        cancelAnimationFrame(railFrame.current);
      }
    },
    [],
  );

  // A drag cannot survive the sidebar collapsing (the handle disappears with it). Drop the gesture and
  // leave the rail at its remembered width rather than stranding a guide over the drawer layout.
  useEffect(() => {
    if (!compact) {
      return;
    }
    railDrag.current = null;
    hideGuide();
    setDragging(false);
  }, [hideGuide, compact, setDragging]);

  const endRailDrag = useCallback(() => {
    if (railDrag.current === null) {
      return;
    }
    railDrag.current = null;
    hideGuide();
    commit(liveRailWidth.current);
    setDragging(false);
  }, [commit, hideGuide, setDragging]);

  const onPointerDown = (event: PointerEvent<HTMLHRElement>) => {
    if (event.button !== 0 || compact) {
      return;
    }
    event.preventDefault();
    const rect = railRef.current?.getBoundingClientRect();
    if (rect === undefined) {
      return;
    }
    event.currentTarget.setPointerCapture(event.pointerId);
    railRect.current = { left: rect.left, top: rect.top, height: rect.height };
    liveRailWidth.current = railWidth;
    pendingWidth.current = railWidth;
    const guide = guideRef.current;
    if (guide !== null) {
      guide.style.height = `${rect.height}px`;
      guide.style.opacity = '1';
    }
    paintGuide(railWidth);
    railDrag.current = { startX: event.clientX };
    setDragging(true);
  };

  const onPointerMove = (event: PointerEvent<HTMLHRElement>) => {
    const drag = railDrag.current;
    if (drag === null) {
      return;
    }
    const next = clampRailWidth(railWidth + event.clientX - drag.startX);
    liveRailWidth.current = next;
    pendingWidth.current = next;
    if (railFrame.current === null) {
      railFrame.current = requestAnimationFrame(paintPending);
    }
  };

  const onPointerEnd = (event: PointerEvent<HTMLHRElement>) => {
    if (railDrag.current === null) {
      return;
    }
    endRailDrag();
    if (event.currentTarget.hasPointerCapture(event.pointerId)) {
      event.currentTarget.releasePointerCapture(event.pointerId);
    }
  };

  const onKeyDown = (event: KeyboardEvent<HTMLHRElement>) => {
    let next: number | null = null;
    if (event.key === 'ArrowLeft') {
      next = railWidth - RAIL_KEYBOARD_STEP;
    } else if (event.key === 'ArrowRight') {
      next = railWidth + RAIL_KEYBOARD_STEP;
    } else if (event.key === 'Home') {
      next = RAIL_MIN_WIDTH;
    } else if (event.key === 'End') {
      next = RAIL_MAX_WIDTH;
    }
    if (next === null) {
      return;
    }
    event.preventDefault();
    liveRailWidth.current = clampRailWidth(next);
    commit(next);
  };

  return {
    railRef,
    railHandleRef,
    guideRef,
    guideBadgeRef,
    railWidth,
    dragging,
    liveRailWidth,
    endRailDrag,
    onPointerDown,
    onPointerMove,
    onPointerEnd,
    onKeyDown,
    onDoubleClick: () => {
      liveRailWidth.current = RAIL_DEFAULT_WIDTH;
      commit(RAIL_DEFAULT_WIDTH);
    },
  };
}
