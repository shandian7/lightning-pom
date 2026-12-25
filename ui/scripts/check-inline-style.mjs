#!/usr/bin/env node
// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * Inline-style colour gate: bare colour literals inside `style={{ }}` are forbidden because they do not
 * follow the theme - a shade picked for one algorithm reads wrong in the other, which is exactly the
 * 13-hardcoded-colours finding the 2026-11-20 audit raised. Colours belong in antd tokens (theme.ts)
 * or CSS variables (`var(--ant-...)`).
 *
 * The scan works on whole style objects, not lines: a colour written on the line after `style={{` is the
 * same literal and used to slip past a line-anchored match. Brace balancing (with string skipping) finds
 * each object's real extent; the allowlist marker may sit anywhere inside that object.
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

const COLOR_IN_STYLE = /#[0-9a-fA-F]{3,8}\b|rgba?\(/;
// Static spacing and type scale belong to the 4px grid / font ladder, not to one-off inline numbers. Width,
// height, left/top and transform stay out: graph layout, icon sizing and runtime-driven dimensions are not
// static decoration. A site that genuinely needs a literal here must carry `lp-inline-style-allow` inside
// its style object and explain why beside it.
const STATIC_SPACING_IN_STYLE =
  /(^|[,{\s])(margin|marginTop|marginBottom|marginLeft|marginRight|padding|paddingTop|paddingBottom|paddingLeft|paddingRight|gap|fontSize)\s*:\s*'?\d+(?:\.\d+)?(?:px)?'?/;

/** Every `style={{ ... }}` object in the source, with its offset and exact text. */
function styleObjects(source) {
  const found = [];
  const start = /style=\{\{/g;
  let match;
  while ((match = start.exec(source)) !== null) {
    let depth = 1;
    let quote = null;
    let index = match.index + match[0].length;
    for (; index < source.length && depth > 0; index += 1) {
      const char = source[index];
      if (quote !== null) {
        if (char === '\\') {
          index += 1;
        } else if (char === quote) {
          quote = null;
        }
        continue;
      }
      if (char === '"' || char === "'" || char === '`') {
        quote = char;
      } else if (char === '{') {
        depth += 1;
      } else if (char === '}') {
        depth -= 1;
      }
    }
    found.push({ start: match.index, end: index, text: source.slice(match.index, index) });
  }
  return found;
}

const offenders = [];

const walk = (dir) => {
  for (const entry of readdirSync(dir)) {
    const full = join(dir, entry);
    if (statSync(full).isDirectory()) {
      walk(full);
    } else if (full.endsWith('.tsx') || full.endsWith('.ts')) {
      const rel = relative(UI_ROOT, full).replaceAll('\\', '/');
      if (ALLOWED.includes(rel)) continue;
      const source = readFileSync(full, 'utf8');
      for (const object of styleObjects(source)) {
        if (object.text.includes('lp-inline-style-allow')) continue;
        const line = source.slice(0, object.start).split('\n').length;
        if (COLOR_IN_STYLE.test(object.text)) {
          offenders.push(`${rel}:${line}: ${source.split('\n')[line - 1].trim().slice(0, 100)}`);
        } else if (STATIC_SPACING_IN_STYLE.test(object.text)) {
          offenders.push(`${rel}:${line}: static spacing/font-size: ${source.split('\n')[line - 1].trim().slice(0, 100)}`);
        }
      }
    }
  }
};

walk(ROOT);

if (offenders.length > 0) {
  console.error('Bare colour literals inside inline styles:');
  for (const line of offenders) console.error(`  ${line}`);
  console.error('\nUse antd tokens, CSS variables, the --lp-space-* grid or shared classes instead;');
  console.error('a deliberate literal needs `lp-inline-style-allow` and a reason inside that style object.');
  process.exit(1);
}
console.log('inline styles: no bare colour literals outside the allowlist');
