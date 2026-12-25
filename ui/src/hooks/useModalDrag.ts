// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import {
  useRef,
  useState,
  type CSSProperties,
  type PointerEvent as ReactPointerEvent,
} from 'react';

/**
 * Drag an antd Modal by its title bar. Ancentered dialogs wider than the viewport's comfort zone need to be
 * pullable aside so an operator can see the screen behind them; the offset is a plain transform layered on
 * top of antd's own centering.
 *
 * Returns the Modal `style` and the pointer handler for the drag handle element.
 */
export function useModalDrag(): {
  style: CSSProperties | undefined;
  handleProps: { onPointerDown: (event: ReactPointerEvent<HTMLDivElement>) => void };
} {
  const [offset, setOffset] = useState({ x: 0, y: 0 });
  const dragRef = useRef<{
    startX: number;
    startY: number;
    baseX: number;
    baseY: number;
  } | null>(null);

  const onPointerDown = (event: ReactPointerEvent<HTMLDivElement>) => {
    if (event.button !== 0) return;
    event.preventDefault();
    // The modal's own box, measured before the drag starts, is what the clamp works against: without it an
    // operator could shove the dialog past a screen edge and have no pointer path back to it.
    const modal = event.currentTarget.closest('.ant-modal-wrap');
    const modalRect = modal instanceof HTMLElement ? modal.getBoundingClientRect() : null;
    dragRef.current = {
      startX: event.clientX,
      startY: event.clientY,
      baseX: offset.x,
      baseY: offset.y,
    };
    const move = (moveEvent: PointerEvent) => {
      const drag = dragRef.current;
      if (drag === null) return;
      let x = drag.baseX + moveEvent.clientX - drag.startX;
      let y = drag.baseY + moveEvent.clientY - drag.startY;
      if (modalRect !== null) {
        x = Math.min(Math.max(x, -modalRect.left), window.innerWidth - modalRect.right);
        y = Math.min(Math.max(y, -modalRect.top), window.innerHeight - modalRect.bottom);
      }
      setOffset({ x, y });
    };
    const end = () => {
      dragRef.current = null;
      window.removeEventListener('pointermove', move);
      window.removeEventListener('pointerup', end);
    };
    window.addEventListener('pointermove', move);
    window.addEventListener('pointerup', end);
  };

  return {
    style:
      offset.x === 0 && offset.y === 0
        ? undefined
        : { transform: `translate(${offset.x}px, ${offset.y}px)` },
    handleProps: { onPointerDown },
  };
}
