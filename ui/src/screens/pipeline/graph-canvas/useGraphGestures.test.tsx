// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, renderHook } from '@testing-library/react';
import { useState, type PointerEvent as ReactPointerEvent } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { useGraphGestures } from './useGraphGestures';
import type { CanvasNode } from './types';

const NODES: CanvasNode[] = [
  { id: 'a', title: 'a', x: 0, y: 0 },
  { id: 'b', title: 'b', x: 256, y: 0 },
];

function pointer(type: string, init: Record<string, unknown> = {}) {
  return {
    type,
    pointerType: 'mouse',
    pointerId: 1,
    button: 0,
    clientX: 0,
    clientY: 0,
    shiftKey: false,
    currentTarget: { setPointerCapture: vi.fn() },
    stopPropagation: vi.fn(),
    preventDefault: vi.fn(),
    ...init,
  } as unknown as ReactPointerEvent<SVGSVGElement>;
}

function renderGestures(overrides: Record<string, unknown> = {}) {
  const onSelect = vi.fn();
  const onMove = vi.fn();
  const onConnect = vi.fn();
  const hook = renderHook(() => {
    const [ids, setIds] = useState<string[]>([]);
    return useGraphGestures({
      nodes: NODES,
      selected: new Set(ids),
      onSelect: (next) => {
        setIds(next);
        onSelect(next);
      },
      onMove,
      onConnect,
      ...overrides,
    });
  });
  act(() => {
    hook.result.current.svgRef.current = {
      clientWidth: 960,
      getScreenCTM: () => ({ inverse: () => ({}) }),
      createSVGPoint: () => ({
        x: 0,
        y: 0,
        matrixTransform() {
          return { x: this.x, y: this.y };
        },
      }),
    } as unknown as SVGSVGElement;
  });
  return { ...hook, onSelect, onMove, onConnect };
}

describe('useGraphGestures', () => {
  let frame: FrameRequestCallback | null = null;

  beforeEach(() => {
    frame = null;
    vi.stubGlobal(
      'requestAnimationFrame',
      vi.fn((callback: FrameRequestCallback) => {
        frame = callback;
        return 1;
      }),
    );
    vi.stubGlobal('cancelAnimationFrame', vi.fn());
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('drags selected nodes through one coalesced preview and commits on release', () => {
    const { result, onSelect, onMove } = renderGestures();
    act(() => {
      result.current.beginNodeDrag(pointer('pointerdown') as never, 'a');
    });
    act(() => {
      result.current.move(pointer('pointermove', { clientX: 30, clientY: 20 }));
      result.current.move(pointer('pointermove', { clientX: 40, clientY: 30 }));
    });
    expect(window.requestAnimationFrame).toHaveBeenCalledTimes(1);
    act(() => frame?.(0));
    expect(result.current.preview.a).toEqual({ x: 40, y: 30 });

    act(() => result.current.end(pointer('pointerup')));
    expect(onSelect).toHaveBeenCalledWith(['a']);
    expect(onMove).toHaveBeenCalledWith({ a: { x: 40, y: 30 } });
    expect(result.current.preview).toEqual({});
  });

  it('adds and removes nodes with shift selection', () => {
    const { result, onSelect } = renderGestures();
    act(() => result.current.selectNode('a', false));
    act(() => result.current.selectNode('b', true));
    expect(onSelect).toHaveBeenLastCalledWith(['a', 'b']);
    act(() => result.current.selectNode('a', true));
    expect(onSelect).toHaveBeenLastCalledWith(['b']);
  });

  it('cancels connection mode with Escape and connects two distinct nodes', () => {
    const { result, onConnect } = renderGestures();
    act(() => result.current.startConnect('a'));
    expect(result.current.connectFrom).toBe('a');
    act(() => {
      window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }));
    });
    expect(result.current.connectFrom).toBeNull();

    act(() => result.current.startConnect('a'));
    act(() => result.current.completeConnect('a', 'a'));
    expect(onConnect).not.toHaveBeenCalled();
    expect(result.current.connectFrom).toBeNull();

    act(() => result.current.startConnect('a'));
    act(() => result.current.completeConnect('a', 'b'));
    expect(onConnect).toHaveBeenCalledWith('a', 'b');
    expect(result.current.connectFrom).toBeNull();
  });

  it('pans with one touch and pinch-zooms with two', () => {
    const { result } = renderGestures();
    act(() => {
      result.current.beginBackground(
        pointer('pointerdown', { pointerType: 'touch', pointerId: 1, clientX: 100 }),
      );
    });
    act(() => {
      result.current.move(
        pointer('pointermove', { pointerType: 'touch', pointerId: 1, clientX: 140 }),
      );
      frame?.(0);
    });
    expect(result.current.pan.x).toBe(-40);

    act(() => {
      result.current.beginBackground(
        pointer('pointerdown', { pointerType: 'touch', pointerId: 2, clientX: 200 }),
      );
    });
    act(() => {
      result.current.move(
        pointer('pointermove', { pointerType: 'touch', pointerId: 1, clientX: 50 }),
      );
      result.current.move(
        pointer('pointermove', { pointerType: 'touch', pointerId: 2, clientX: 250 }),
      );
      frame?.(0);
    });
    expect(result.current.zoom).toBeGreaterThan(1);
    act(() => {
      result.current.end(pointer('pointerup', { pointerType: 'touch', pointerId: 2 }));
    });
  });

  it('zooms from the wheel and clamps toolbar zoom actions', () => {
    const { result } = renderGestures();
    act(() => result.current.wheel(pointer('wheel', { deltaY: -1000 }) as never));
    expect(result.current.zoom).toBe(2);
    act(() => result.current.zoomBy(-10));
    expect(result.current.zoom).toBe(0.35);
    act(() => result.current.resetView());
    expect(result.current.zoom).toBe(1);
    expect(result.current.pan).toEqual({ x: 0, y: 0 });
  });
});
