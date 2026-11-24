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
        if (COLOR_IN_STYLE.test(line)) {
          offenders.push(`${rel}:${index + 1}: ${line.trim().slice(0, 100)}`);
        }
      });
    }
  }
};

walk(ROOT);

if (offenders.length > 0) {
  console.error('Bare colour literals inside inline styles:');
  for (const line of offenders) console.error(`  ${line}`);
  console.error('\nUse antd tokens (ui/src/theme.ts) or CSS variables instead;');
  console.error('a locked surface may join the allowlist only with a comment at the site.');
  process.exit(1);
}
console.log('inline styles: no bare colour literals outside the allowlist');
