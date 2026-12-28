// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useEffect, useRef } from 'react';

/**
 * Escape cancels the canvas's in-flight gestures: a connection mode with no click on a node is a trap,
 * and a half-drawn selection box or node drag has no other cancel path before pointer-up commits it.
 */
export function useGestureEscape(options: {
  connectFrom: string | null;
  onCancelConnect: () => void;
  onCancelDrag: () => void;
  onCancelSelection: () => void;
}) {
  const current = useRef(options);
  current.current = options;
  useEffect(() => {
    const cancel = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return;
      const latest = current.current;
      if (latest.connectFrom !== null) latest.onCancelConnect();
      latest.onCancelDrag();
      latest.onCancelSelection();
    };
    window.addEventListener('keydown', cancel);
    return () => window.removeEventListener('keydown', cancel);
  }, []);
}
