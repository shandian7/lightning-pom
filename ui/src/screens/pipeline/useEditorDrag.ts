// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useRef, useState, type PointerEvent as ReactPointerEvent } from 'react';

/**
 * Drag-to-offset for the pipeline editor modal. The offset is a plain transform: antd keeps centering the
 * dialog, this shifts it aside so an operator can see the list or a run graph behind the wide editor.
 */
export function useEditorDrag() {
  const [offset, setOffset] = useState({ x: 0, y: 0 });
  const dragRef = useRef<{
    startX: number;
    startY: number;
    baseX: number;
    baseY: number;
  } | null>(null);

  const beginDrag = (event: ReactPointerEvent<HTMLDivElement>) => {
    if (event.button !== 0) return;
    event.preventDefault();
    dragRef.current = {
      startX: event.clientX,
      startY: event.clientY,
      baseX: offset.x,
      baseY: offset.y,
    };
    const move = (moveEvent: PointerEvent) => {
      const drag = dragRef.current;
      if (drag === null) return;
      setOffset({
        x: drag.baseX + moveEvent.clientX - drag.startX,
        y: drag.baseY + moveEvent.clientY - drag.startY,
      });
    };
    const end = () => {
      dragRef.current = null;
      window.removeEventListener('pointermove', move);
      window.removeEventListener('pointerup', end);
    };
    window.addEventListener('pointermove', move);
    window.addEventListener('pointerup', end);
  };

  return { offset, beginDrag };
}
