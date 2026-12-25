#!/usr/bin/env node
// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * Component size ratchet for the console.
 *
 * <p>An oversized screen or a component holding half the page's state is harder to test and change than a
 * set of small containers; the scan on 2026-12-15 found 68 non-test `.tsx` files above 250 lines, with
 * `KnowledgeCard.tsx` at 1,007 lines and 28 `useState` calls. This gate refuses new growth: a file over
 * either ceiling must already carry its recorded ceiling in `component-size-baseline.json`, and its size or
 * state count may only go down. Once a file is back under both ceilings its baseline entry is stale and is
 * removed with `node scripts/check-component-size.mjs --write`.
 *
 * Hook files (`use*.ts`) are scanned too: a hook that owns twenty `useState` calls is the same state
 * concentration as a component with twenty, just spread across its consumers. The 2026-12-18 pass
 * brought them under the ratchet; non-hook `.ts` files (api clients, messages, theme, models) are data
 * and are intentionally out of scope.
 */
import { existsSync, readdirSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

const UI_ROOT = fileURLToPath(new URL('..', import.meta.url));
const SRC_ROOT = join(UI_ROOT, 'src');
const BASELINE_PATH = join(UI_ROOT, 'scripts', 'component-size-baseline.json');

/** Ceilings for a non-test `.tsx` file. Above either one, the file needs a baseline entry. */
const LINE_CEILING = 250;
const STATE_CEILING = 12;

function isTestFile(name) {
  return name.includes('.test.') || name.includes('.spec.');
}

/** A component file, or a hook file (`use*.ts`); plain `.ts` data/model files are out of scope. */
function isMeasuredFile(name) {
  return (name.endsWith('.tsx') || (name.startsWith('use') && name.endsWith('.ts'))) && !isTestFile(name);
}

function collect(dir, files = []) {
  for (const entry of readdirSync(dir)) {
    const full = join(dir, entry);
    if (statSync(full).isDirectory()) {
      collect(full, files);
    } else if (isMeasuredFile(entry)) {
      files.push(full);
    }
  }
  return files;
}

/** ADR 0012 adds a three-line Apache-2.0 header; this ratchet measures code, not boilerplate. */
const LICENSE_HEADER = /^(?:\/\/|#|--|rem )\s*Copyright 2026 LightningPom contributors\r?\n(?:.*License-Identifier: Apache-2\.0)\r?\n\r?\n/;

function measure(full) {
  const source = readFileSync(full, 'utf8').replace(LICENSE_HEADER, '');
  const newlines = source.match(/\n/g)?.length ?? 0;
  const lines = source.endsWith('\n') ? newlines : newlines + 1;
  const useState = source.match(/\buseState\b/g)?.length ?? 0;
  return { lines, useState };
}

function measureAll() {
  const measured = new Map();
  for (const full of collect(SRC_ROOT)) {
    const rel = relative(UI_ROOT, full).replaceAll('\\', '/');
    measured.set(rel, measure(full));
  }
  return measured;
}

const measured = measureAll();
const write = process.argv.includes('--write');

if (write) {
  const next = {};
  for (const [rel, size] of [...measured.entries()].sort(([a], [b]) => a.localeCompare(b))) {
    if (size.lines > LINE_CEILING || size.useState > STATE_CEILING) {
      next[rel] = size;
    }
  }
  writeFileSync(BASELINE_PATH, `${JSON.stringify(next, null, 2)}\n`);
  console.log(`component-size: wrote ${Object.keys(next).length} baseline entries`);
  process.exit(0);
}

if (!existsSync(BASELINE_PATH)) {
  console.error('[component-size] baseline is missing; run `node scripts/check-component-size.mjs --write` once and commit it');
  process.exit(1);
}

const baseline = JSON.parse(readFileSync(BASELINE_PATH, 'utf8'));
const violations = [];

for (const [rel, size] of [...measured.entries()].sort(([a], [b]) => a.localeCompare(b))) {
  const recorded = baseline[rel];
  const overCeiling = size.lines > LINE_CEILING || size.useState > STATE_CEILING;
  if (recorded === undefined) {
    if (overCeiling) {
      violations.push(
        `${rel}: ${size.lines} lines / ${size.useState} useState exceeds the ` +
          `${LINE_CEILING}-line / ${STATE_CEILING}-useState ceiling; split it before adding it`,
      );
    }
    continue;
  }
  if (size.lines > recorded.lines) {
    violations.push(`${rel}: grew from ${recorded.lines} to ${size.lines} lines`);
  }
  if (size.useState > recorded.useState) {
    violations.push(`${rel}: grew from ${recorded.useState} to ${size.useState} useState calls`);
  }
  if (!overCeiling) {
    violations.push(
      `${rel}: is now under both ceilings (${size.lines} lines / ${size.useState} useState); ` +
        'run `node scripts/check-component-size.mjs --write` to retire its baseline entry',
    );
  }
}

for (const rel of Object.keys(baseline)) {
  if (!measured.has(rel)) {
    violations.push(`${rel}: baseline entry has no source file; run \`node scripts/check-component-size.mjs --write\``);
  }
}

if (violations.length > 0) {
  console.error('Component size ratchet failed:');
  for (const line of violations) console.error(`  ${line}`);
  console.error(
    '\nSplit the component or extract a hook; shrink-only baseline regeneration: ' +
      '`node scripts/check-component-size.mjs --write`.',
  );
  process.exit(1);
}

console.log(
  `component-size: ${measured.size} components checked, ${Object.keys(baseline).length} ` +
    `baselined - ceiling ${LINE_CEILING} lines / ${STATE_CEILING} useState`,
);
