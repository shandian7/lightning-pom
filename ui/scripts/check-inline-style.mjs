#!/usr/bin/env node
/**
 * Inline-style colour gate: bare colour literals inside `style={{ }}` are forbidden because they do not
 * follow the theme - a shade picked for one algorithm reads wrong in the other, which is exactly the
 * 13-hardcoded-colours finding the 2026-11-20 audit raised (D4). Colours belong in antd tokens (theme.ts)
 * or CSS variables (`var(--ant-...)`).
 *
 * The allowlist below is the deliberate residue: surfaces whose palette is locked regardless of theme
 * (the terminal's fixed dark viewport). Each entry carries a comment at the site itself; extending this
 * list requires the same comment in place.
 */
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

// Resolved from this file, not from the caller's cwd: the gate runs it with ui/ as the working
// directory, but a bare `pnpm check:style` from the repository root must read the same files and
// judge them by the same allowlist rather than reporting every locked surface as an offender.
const UI_ROOT = fileURLToPath(new URL('..', import.meta.url));
const ROOT = join(UI_ROOT, 'src');
const ALLOWED = [
  'src/screens/assets/TerminalPanel.tsx', // the terminal viewport is always dark, matching the xterm theme
];

const COLOR_IN_STYLE = /style=\{\{[^}]*(#[0-9a-fA-F]{3,8}\b|rgba?\()/;
// Static spacing and type scale belong to the 4px grid / font ladder, not to one-off inline numbers. Width,
// height, left/top and transform stay out: graph layout, icon sizing and runtime-driven dimensions are not
// static decoration. A site that genuinely needs a literal here must carry `lp-inline-style-allow` on the
// same line and explain why beside it.
const STATIC_SPACING_IN_STYLE =
  /style=\{\{[^}]*\b(margin|marginTop|marginBottom|marginLeft|marginRight|padding|paddingTop|paddingBottom|paddingLeft|paddingRight|gap|fontSize)\s*:\s*'?\d+(?:\.\d+)?(?:px)?'?/;
const offenders = [];

const walk = (dir) => {
  for (const entry of readdirSync(dir)) {
    const full = join(dir, entry);
    if (statSync(full).isDirectory()) {
      walk(full);
    } else if (full.endsWith('.tsx')) {
      const rel = relative(UI_ROOT, full).replaceAll('\\', '/');
      if (ALLOWED.includes(rel)) continue;
      const lines = readFileSync(full, 'utf8').split('\n');
      lines.forEach((line, index) => {
        const allowed = line.includes('lp-inline-style-allow');
        if (!allowed && COLOR_IN_STYLE.test(line)) {
          offenders.push(`${rel}:${index + 1}: ${line.trim().slice(0, 100)}`);
        }
        if (!allowed && STATIC_SPACING_IN_STYLE.test(line)) {
          offenders.push(`${rel}:${index + 1}: static spacing/font-size: ${line.trim().slice(0, 100)}`);
        }
      });
    }
  }
};

walk(ROOT);

if (offenders.length > 0) {
  console.error('Bare colour literals inside inline styles:');
  for (const line of offenders) console.error(`  ${line}`);
  console.error('\nUse antd tokens, CSS variables, the --lp-space-* grid or shared classes instead;');
  console.error('a deliberate literal needs `lp-inline-style-allow` and a reason on that same line.');
  process.exit(1);
}
console.log('inline styles: no bare colour literals outside the allowlist');
