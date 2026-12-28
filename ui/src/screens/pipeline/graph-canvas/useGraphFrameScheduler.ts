// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useRef } from 'react';
import type { GraphPoint } from '../graphModel';
import type { BoxState } from './geometry';

/** Coalesces pointer-move updates so at most one state commit per animation frame is rendered. */
export type PendingFrame = {
  preview?: Record<string, GraphPoint>;
  pan?: GraphPoint;
  selectionBox?: BoxState | null;
};

/**
 * Batches transient canvas updates into one animation frame. The pending record is mutated in place by
 * the gesture handlers and drained synchronously by `flush` on pointer-up.
 */
export function useGraphFrameScheduler(apply: (next: PendingFrame) => void) {
  const frameRef = useRef<number | null>(null);
  const pendingRef = useRef<PendingFrame>({});
  const applyRef = useRef(apply);
  applyRef.current = apply;

  const flush = useCallback(() => {
    if (frameRef.current !== null) {
      window.cancelAnimationFrame(frameRef.current);
      frameRef.current = null;
    }
    const next = pendingRef.current;
    pendingRef.current = {};
    applyRef.current(next);
  }, []);

  const schedule = useCallback(() => {
    if (frameRef.current !== null) return;
    frameRef.current = window.requestAnimationFrame(() => {
      frameRef.current = null;
      const next = pendingRef.current;
      pendingRef.current = {};
      applyRef.current(next);
    });
  }, []);

  useEffect(
    () => () => {
      if (frameRef.current !== null) window.cancelAnimationFrame(frameRef.current);
    },
    [],
  );

  return { pending: pendingRef, schedule, flush };
}
