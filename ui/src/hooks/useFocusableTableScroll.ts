// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useEffect } from 'react';

/**
 * A horizontally scrolling antd table body is a keyboard region: without a tab stop, an operator who does
 * not use a pointer cannot reach columns past the right edge. antd does not put `tabIndex` on that inner
 * `.ant-table-content` div, so the console makes it focusable once per mutation. The rule is deliberately
 * limited to that class; ordinary page overflow already has the shell's own scroll containers.
 *
 * The stop exists only while the body really scrolls: a fixed tab stop on every dense screen was an empty
 * resting place for keyboard users, and the old body-wide attribute observer ran a full re-scan on every
 * class/style change the polling screens make. Child-list mutations and resizes are what change a table's
 * width in practice.
 */
export function useFocusableTableScroll(): void {
  useEffect(() => {
    const update = () => {
      for (const region of document.querySelectorAll<HTMLElement>('.ant-table-content')) {
        region.tabIndex = region.scrollWidth > region.clientWidth + 1 ? 0 : -1;
      }
    };
    update();
    const observer = new MutationObserver(update);
    observer.observe(document.body, { subtree: true, childList: true });
    window.addEventListener('resize', update);
    return () => {
      observer.disconnect();
      window.removeEventListener('resize', update);
    };
  }, []);
}
