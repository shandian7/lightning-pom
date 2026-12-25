// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useRef, useState } from 'react';

/** Briefly marks the freshly ingested row so the operator can see where it landed, then clears itself. */
export function useKbHighlight() {
  const [highlighted, setHighlighted] = useState<string | null>(null);
  const highlightTimer = useRef<number | null>(null);
  useEffect(
    () => () => {
      if (highlightTimer.current !== null) {
        window.clearTimeout(highlightTimer.current);
      }
    },
    [],
  );
  const flashRow = useCallback((id: string) => {
    setHighlighted(id);
    if (highlightTimer.current !== null) {
      window.clearTimeout(highlightTimer.current);
    }
    highlightTimer.current = window.setTimeout(() => setHighlighted(null), 4000);
  }, []);
  return { highlighted, flashRow };
}
