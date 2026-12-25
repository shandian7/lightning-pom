// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useState } from 'react';
import { readStoredValue, writeStoredValue } from '../utils/storage';

const RAIL_COLLAPSED_KEY = 'lightningpom:v1:rail-collapsed';

/**
 * The operator's own choice to narrow the rail to its icon strip. Deliberately separate from the 992px
 * compact breakpoint - that one is the viewport's decision, this one is remembered per browser like the
 * theme and language, and survives a window resize.
 */
export function useRailCollapsed() {
  const [collapsed, setCollapsed] = useState(() => readStoredValue(RAIL_COLLAPSED_KEY) === '1');

  const toggle = useCallback(() => {
    setCollapsed((current) => {
      const next = !current;
      writeStoredValue(RAIL_COLLAPSED_KEY, next ? '1' : '0');
      return next;
    });
  }, []);

  return { collapsed, toggle };
}
