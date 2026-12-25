// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

// Typography guard for the console's single-source-of-truth type scale.
//
// The scale (12 small / 13 body / 14 card & section titles / 15 large titles / 20 page titles) lives
// in two coordinated places: AntD component tokens (src/theme.ts, which reach portals like Modal,
// Drawer and Dropdown) and the CSS variables --lp-font-* (src/styles.css). This script keeps both
// honest by failing when:
//   1. a stylesheet rule scopes an antd class under a page container again - the exact pattern that
//      left dialogs and drawers off the scale while the page body matched;
//   2. --lp-font-lg drifts back to the old 16px dual track;
//   3. any of the five --lp-font-* rungs disappears.
import fs from 'node:fs';

const css = fs.readFileSync(new URL('../src/styles.css', import.meta.url), 'utf8');

let failed = false;

const pageScoped = css.match(/\.lp-page\s+[^\{]*\.ant-/g);
if (pageScoped !== null) {
  console.error(
    `[typography-guard] rules scoping antd classes under .lp-page are not allowed ` +
      `(typography belongs to ConfigProvider tokens; these never reach portals):\n${pageScoped.join('\n')}`,
  );
  failed = true;
}

if (/--lp-font-lg\s*:\s*16px/.test(css)) {
  console.error('[typography-guard] --lp-font-lg must stay at 15px - the 16px dual track is gone');
  failed = true;
}

for (const rung of ['xs', 'sm', 'md', 'lg', 'xl']) {
  if (!new RegExp(`--lp-font-${rung}\\s*:\\s*[0-9.]+px`).test(css)) {
    console.error(`[typography-guard] --lp-font-${rung} is missing from src/styles.css`);
    failed = true;
  }
}

// The 12px xs rung is the floor for anything an operator must read. A bare 10px/11px literal slips past
// the rung check and lands on status labels and metadata, where it is neither scalable nor AA-sized.
// Equipment labels, the resize badge and the nav caret are the documented exception: Latin-only,
// non-semantic texture that must stay out of the reading measure.
const MICRO_ALLOWED = [
  '.lp-page-code',
  '.lp-tech-code',
  '.lp-me-caret',
  '.lp-rail-guide-badge',
  '.lp-nav-group .anticon',
];
for (const match of css.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
  const rawSelectors = match[1];
  // A comment may sit above a selector group; only the last line is the selector list.
  const selectors = rawSelectors.trim().split('\n').filter((line) => !line.trim().startsWith('/*')).pop() ?? '';
  const declarations = match[2];
  const micro = /font-size:\s*(10|11)px/.exec(declarations);
  if (micro === null) continue;
  const allowed = MICRO_ALLOWED.some((name) => selectors.includes(name));
  if (!allowed) {
    console.error(
      `[typography-guard] ${selectors.trim()} uses ${micro[0]} - below the 12px xs floor; ` +
        'use var(--lp-font-xs) or add a documented micro-label exception',
    );
    failed = true;
  }
}

if (failed) {
  process.exit(1);
}
console.log('typography: one scale, no page-scoped antd overrides');
