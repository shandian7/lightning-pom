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

if (failed) {
  process.exit(1);
}
console.log('typography: one scale, no page-scoped antd overrides');
