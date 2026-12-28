#!/usr/bin/env node
// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * Guards the per-language catalog split: the English catalog must be emitted as its own lazily
 * fetched chunk that is never part of the entry first-paint closure nor of any route's first-paint
 * closure. Without this check, one static `import { en }` in a shared module would silently fold
 * ~180 KB of source text back into the first paint while every byte-budget gate stayed green.
 */
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const REPORT = fileURLToPath(new URL('../reports/bundle-report.json', import.meta.url));

/**
 * Returns the failure sentences for a bundle report; an empty array means the English catalog is
 * lazy and absent from every first-paint closure.
 */
export function evaluateEnglishCatalogSplit(report) {
  const failures = [];
  if (report?.schema !== 1 || !Array.isArray(report.chunks) || !Array.isArray(report.entry?.chunks)) {
    return { failures: ['unsupported or incomplete bundle report'], englishChunks: [] };
  }
  const english = report.chunks.filter((chunk) => /(^|\/)catalog-en-[^/]*\.js$/.test(chunk.fileName));
  const englishNames = new Set(english.map((chunk) => chunk.fileName));
  if (english.length === 0) {
    failures.push('no catalog-en-*.js chunk found (the English catalog was not split out)');
  }
  const entryChunks = new Set(report.entry.chunks);
  for (const name of englishNames) {
    if (entryChunks.has(name)) {
      failures.push(`English catalog ${name} is in the entry first-paint closure`);
    }
  }
  for (const chunk of report.chunks) {
    if (englishNames.has(chunk.fileName)) {
      if (chunk.isEntry || chunk.entryShared || (chunk.routes ?? []).length > 0) {
        failures.push(`English catalog ${chunk.fileName} is marked as first-paint shared/entry code`);
      }
    } else {
      const directImports = chunk.imports ?? [];
      for (const imported of directImports) {
        if (englishNames.has(imported)) {
          failures.push(`${chunk.fileName} statically imports the English catalog ${imported}`);
        }
      }
    }
  }
  for (const [route, info] of Object.entries(report.routes ?? {})) {
    const closure = new Set(info.chunks ?? []);
    for (const name of englishNames) {
      if (closure.has(name)) {
        failures.push(`route ${route} pulls English catalog ${name} into its first paint`);
      }
    }
  }
  return { failures, englishChunks: [...englishNames], englishBytes: english.reduce((s, c) => s + c.bytes, 0) };
}

export function main() {
  let report;
  try {
    report = JSON.parse(readFileSync(REPORT, 'utf8'));
  } catch (error) {
    console.error(`i18n lazy gate cannot read its inputs (run \`pnpm build\` first): ${error.message}`);
    return 1;
  }
  const { failures, englishChunks, englishBytes } = evaluateEnglishCatalogSplit(report);
  if (failures.length > 0) {
    console.error('i18n lazy loading gate failed:');
    for (const line of failures) console.error(`  ${line}`);
    return 1;
  }
  console.log(
    `i18n lazy: ${englishChunks.length} English catalog chunk(s) (${englishBytes} bytes) outside first paint`,
  );
  return 0;
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  process.exit(main());
}
