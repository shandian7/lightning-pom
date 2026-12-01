import { configure } from '@testing-library/react';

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
// names another locale, so every run starts from the same place.
window.localStorage.setItem('lightningpom:v1:locale', 'zh');
