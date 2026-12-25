// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useState } from 'react';
import { readStoredValue, writeStoredValue } from '../utils/storage';

const RAIL_WIDTH_KEY = 'lightningpom:v1:rail-width';
const LEGACY_RAIL_WIDTH_KEY = 'lightningpom-rail-width';
export const RAIL_DEFAULT_WIDTH = 180;
export const RAIL_MIN_WIDTH = 160;
export const RAIL_MAX_WIDTH = 320;

/** The rail's width is an integer between the two bounds; a stored value outside them is a stale preference. */
export function clampRailWidth(value: number): number {
  return Math.min(RAIL_MAX_WIDTH, Math.max(RAIL_MIN_WIDTH, Math.round(value)));
}

function readRailWidth(): number {
  const stored = Number(readStoredValue(RAIL_WIDTH_KEY, LEGACY_RAIL_WIDTH_KEY));
  return Number.isFinite(stored) && stored > 0 ? clampRailWidth(stored) : RAIL_DEFAULT_WIDTH;
}

/**
 * The navigation rail is a split pane, not a fixed column. Its width is the operator's, remembered across
 * sessions the same way the theme and the language are.
 *
 * <p>The hook deliberately holds only the committed width. The gesture itself is painted straight onto the
 * Sider element by the caller (see `WorkConsole`): a `setState` per pointer move re-renders the rail, the
 * menu and the mounted screen sixty times a second, which is exactly the stutter a splitter must not have.
 * `commit` is the one write that survives the gesture.
 */
export function useRailWidth() {
  const [width, setWidth] = useState(readRailWidth);
  const [dragging, setDragging] = useState(false);

  const commit = useCallback((next: number) => {
    const clamped = clampRailWidth(next);
    setWidth(clamped);
    writeStoredValue(RAIL_WIDTH_KEY, String(clamped));
  }, []);

  // A drag that leaves the divider should not paint a text selection across the console, and the cursor
  // should stay a splitter until the pointer is released.
  useEffect(() => {
    document.body.classList.toggle('lp-resizing', dragging);
    return () => document.body.classList.remove('lp-resizing');
  }, [dragging]);

  return { width, dragging, setDragging, commit };
}
