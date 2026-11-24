import { act, cleanup, renderHook } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import {
  RAIL_DEFAULT_WIDTH,
  RAIL_MAX_WIDTH,
  RAIL_MIN_WIDTH,
  clampRailWidth,
  useRailWidth,
} from './useRailWidth';

/**
 * The rail is the one piece of shell geometry an operator can change. These cases hold the three things a
 * splitter must not get wrong: the remembered width comes back, a stale stored value cannot put the rail
 * outside its bounds, and a drag writes once on release rather than on every frame.
 */
afterEach(() => {
  cleanup();
  window.localStorage.clear();
  document.body.classList.remove('lp-resizing');
});

describe('the navigation rail width', () => {
  it('starts at the designed width when nothing was remembered', () => {
    const { result } = renderHook(() => useRailWidth());
    expect(result.current.width).toBe(RAIL_DEFAULT_WIDTH);
  });

  it('restores a remembered width and clamps one that predates the current bounds', () => {
    window.localStorage.setItem('lightningpom-rail-width', '240');
    const remembered = renderHook(() => useRailWidth());
    expect(remembered.result.current.width).toBe(240);
    cleanup();

    window.localStorage.setItem('lightningpom-rail-width', '9999');
    const stale = renderHook(() => useRailWidth());
    expect(stale.result.current.width).toBe(RAIL_MAX_WIDTH);
  });

  it('clamps every path to the same bounds', () => {
    expect(clampRailWidth(0)).toBe(RAIL_MIN_WIDTH);
    expect(clampRailWidth(RAIL_MAX_WIDTH + 1)).toBe(RAIL_MAX_WIDTH);
    expect(clampRailWidth(211.6)).toBe(212);
  });

  it('commits one clamped value and remembers it', () => {
    const { result } = renderHook(() => useRailWidth());

    act(() => result.current.commit(260));
    expect(result.current.width).toBe(260);
    expect(window.localStorage.getItem('lightningpom-rail-width')).toBe('260');

    act(() => result.current.commit(9999));
    expect(result.current.width).toBe(RAIL_MAX_WIDTH);
    expect(window.localStorage.getItem('lightningpom-rail-width')).toBe(String(RAIL_MAX_WIDTH));
  });

  it('marks the body while dragging so the console cannot paint a text selection', () => {
    const { result } = renderHook(() => useRailWidth());

    act(() => result.current.setDragging(true));
    expect(document.body.classList.contains('lp-resizing')).toBe(true);

    act(() => result.current.setDragging(false));
    expect(document.body.classList.contains('lp-resizing')).toBe(false);
  });
});
