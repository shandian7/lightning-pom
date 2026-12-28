// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Modal } from 'antd';
import { configure, cleanup } from '@testing-library/react';
import { act } from 'react';
import { afterEach } from 'vitest';

// Vitest's coverage instrumentation makes the first render and the mocked re-reads slower than
// testing-library's 1s default for findBy/waitFor. A slow CI runner is not a broken console: give
// async queries a ceiling that still fails a genuinely stuck UI instead of a slow one.
configure({ asyncUtilTimeout: 5_000 });

// jsdom implements neither matchMedia nor scrollTo nor Element.scrollIntoView; Ant Design reads the first at
// import and the FailureAlert scrolls an alert into view when it shows it. The scroll stubs are inert for the
// assertions the tests make.
// The media stub answers width queries against jsdom's own viewport (1024px), which lands on the desktop
// shape - the layout the unit tests and the e2e viewport (1280×800) are both written against; without it
// the breakpoint observer would report a sub-768 window and fold the navigation into its closed drawer.
if (typeof window.matchMedia === 'undefined') {
  window.matchMedia = ((query: string) => {
    const minWidth = /min-width:\s*(\d+)/.exec(query);
    return {
      matches: minWidth !== null && window.innerWidth >= Number(minWidth[1]),
      media: query,
      onchange: null,
      addListener: () => {},
      removeListener: () => {},
      addEventListener: () => {},
      removeEventListener: () => {},
      dispatchEvent: () => false,
    };
  }) as typeof window.matchMedia;
}
window.scrollTo = (() => {}) as typeof window.scrollTo;
if (typeof Element.prototype.scrollIntoView === 'undefined') {
  Element.prototype.scrollIntoView = () => {};
}
// jsdom 31.3 enforces the Pointer Events active-pointer registry on setPointerCapture, but
// testing-library's synthetic fireEvent.pointerDown never populates it. Track active pointers from
// the dispatched events so the spec's NotFoundError check stays intact for genuinely unknown ids.
const activePointers = new Set<number>();
document.addEventListener('pointerdown', (event) => activePointers.add(event.pointerId), true);
for (const type of ['pointerup', 'pointercancel'] as const) {
  document.addEventListener(type, (event) => activePointers.delete(event.pointerId), true);
}
function assertActivePointer(pointerId: number): void {
  if (!activePointers.has(pointerId)) {
    throw new DOMException(
      `No active pointer with the given id (${pointerId}) is found.`,
      'NotFoundError',
    );
  }
}
Element.prototype.setPointerCapture = ((pointerId: number) => {
  assertActivePointer(pointerId);
  // Capture itself is inert in tests: gesture endings are driven through window listeners.
}) as typeof Element.prototype.setPointerCapture;
Element.prototype.releasePointerCapture = ((pointerId: number) => {
  assertActivePointer(pointerId);
}) as typeof Element.prototype.releasePointerCapture;

// Ant Design's Popconfirm mounts a resize observer when its overlay opens; jsdom has none. The stub is
// inert for the assertions here - what matters is that opening the overlay does not throw before the
// operator's confirmation can be clicked.
if (typeof globalThis.ResizeObserver === 'undefined') {
  globalThis.ResizeObserver = class {
    observe() {}
    unobserve() {}
    disconnect() {}
  } as unknown as typeof ResizeObserver;
}

// Ant Design measures rendered label text against a canvas (dropdown and drawer sizing); jsdom's own
// getContext is a stub that logs an unimplemented warning on every call, so it is replaced outright with
// the crude measure the sizing code only uses for its floor.
HTMLCanvasElement.prototype.getContext = (() => ({
  measureText: (text: string) => ({ width: text.length * 8 }),
})) as unknown as typeof HTMLCanvasElement.prototype.getContext;

// The locale store reads once at module load; the tests below assume the default reading unless one
// names another locale, so every run starts from the same place. Tests switch language synchronously, so the
// lazily split English catalog is fetched here before any test body runs.
window.localStorage.setItem('lightningpom:v1:locale', 'zh');
const { ensureEnglishCatalog } = await import('../i18n/i18n');
await ensureEnglishCatalog();

// React 19 schedules queued work on a MessageChannel task. A single `setTimeout(0)` turn can end before that
// callback lands, and under coverage instrumentation the two races more often; the environment then tears down
// with an update still queued and Vitest reports it as an unhandled `window is not defined`. `act` drains the
// queue through React itself, which is the only drain that knows about scheduler tasks.
(globalThis as Record<string, unknown>).IS_REACT_ACT_ENVIRONMENT = true;

// antd Modal/Drawer/Popconfirm keep motion and portal-destroy work scheduled after a test's final click,
// and unmounting schedules React work of its own. Under coverage that work can outlive the jsdom environment
// and hit a scheduler task after `window` has gone, which Vitest reports as an unhandled error against
// whichever file was running. Removing portal DOM is not enough: a command-style `Modal.confirm` owns a
// React root of its own, and only `Modal.destroyAll` unmounts it. The rest drains the unmount's work on
// both sides before the environment goes.
afterEach(async () => {
  await act(async () => {
    Modal.destroyAll();
  });
  cleanup();
  await act(async () => {});
  // Antd's motion closes over a timer or a frame, and the settle can enqueue React work well after the
  // zero-delay turns have passed. Two 20ms windows cover that settle without turning the suite slow.
  for (let turn = 0; turn < 2; turn += 1) {
    await new Promise((resolve) => setTimeout(resolve, 20));
  }
  document
    .querySelectorAll('.ant-modal-root, .ant-drawer-open, .ant-popover, .ant-select-dropdown')
    .forEach((node) => {
      node.remove();
    });
});
