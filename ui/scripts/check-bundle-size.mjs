#!/usr/bin/env node
// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * Bundle budget gate: reads the built assets the delivery writes into the gateway's static
 * resources and fails when the payload outgrows its budget. The chunk splitting in vite.config.ts is
 * deliberate; without an assertion, one careless dependency ships a megabyte to first paint and nobody
 * notices until an operator on a slow link does.
 *
 * Budgets are generous on purpose - they are a ceiling against dependency explosions, not a tuning
 * tool. Raising one is a deliberate change, like raising the coverage floors.
 */
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

// `fileURLToPath`, not `.pathname`: on Windows the latter keeps the leading `/` of `E:/...`, so the
// path is read as a relative name and the scan dies with `ENOENT: E:\E:\...` - the gate was
// unrunnable on the platform that produced the readings it was meant to check.
const ASSETS = fileURLToPath(
  new URL('../../next-access-gateway/src/main/resources/static/assets', import.meta.url),
);

// 3,200,000 -> 3,250,000 on 2026-12-06: measured 3,209,210 after the UX anti-pattern batch (the entity
// selectors and their domain wrappers, the enum vocabulary in both catalogues, and the actor/id columns
// reading through IdentifierText). Vendor chunks are unchanged; the largest is still the antd-vendor pair.
// 3,250,000 -> 3,350,000 on 2026-12-07: measured 3,281,240 after the lazy AI chat/model-settings screen
// and its SSE client. Growth is confined to the AiScreen chunk and shared API/i18n data; the largest
// chunk remains the unchanged 428,443-byte antd-vendor pair.
// 3,350,000 -> 3,360,000 on 2026-12-10: measured 3,351,952 after the external MCP server screens and
// the foldable navigation sections (with their contract registry refresh). Vendor chunks are unchanged;
// the largest is still the antd-vendor pair, at 414,714 bytes.
// 3,380,000 -> 3,400,000 on 2026-12-16: measured 3,384,210 after the code-smell remediation split
// (AiModels/Pipelines/PipelineGrants components, api/pipeline sub-domain modules, shared stream/search
// helpers and the refreshed API contract). The extra modules cost ~5.7 KB of chunk wiring; no
// dependency was added, the vendor chunks are unchanged, and the largest chunk is still 414,714 bytes.
// 3,400,000 -> 3,410,000 on 2026-12-17: measured 3,404,664 after splitting the remaining 20 oversized
// console components into hooks, columns and dialogs. No dependency was added; vendor chunks and the
// 414,714-byte largest chunk are unchanged, and the growth is wiring in the lazy screen chunks.
const BUDGET_TOTAL_BYTES = 3_410_000;
const BUDGET_CHUNK_BYTES = 600 * 1024;

// The total is the trend ceiling; first paint is a different question. Sum the chunks the built
// index.html actually pulls (script + modulepreload) so a regression in the entry path shows up here
// rather than only inside the grand total.
const ENTRY_HTML = join(ASSETS, '..', 'index.html');
function entryChunkTotal(sizes) {
  let html;
  try {
    html = readFileSync(ENTRY_HTML, 'utf8');
  } catch {
    return null;
  }
  const names = new Set([...html.matchAll(/assets\/([\w.-]+\.js)/g)].map((match) => match[1]));
  const entry = sizes.filter((file) => names.has(file.name));
  return { bytes: entry.reduce((sum, file) => sum + file.bytes, 0), count: entry.length };
}

const sizes = readdirSync(ASSETS)
  .filter((name) => name.endsWith('.js'))
  .map((name) => ({ name, bytes: statSync(join(ASSETS, name)).size }));

const total = sizes.reduce((sum, file) => sum + file.bytes, 0);
const failures = [];
for (const file of sizes) {
  if (file.bytes > BUDGET_CHUNK_BYTES) {
    failures.push(`${file.name}: ${file.bytes} bytes (chunk budget ${BUDGET_CHUNK_BYTES})`);
  }
}
if (total > BUDGET_TOTAL_BYTES) {
  failures.push(`total JS: ${total} bytes (budget ${BUDGET_TOTAL_BYTES})`);
}

if (failures.length > 0) {
  console.error('Bundle budget exceeded:');
  for (const line of failures) console.error(`  ${line}`);
  console.error('\nAudit the dependency first; raise the budget only as a deliberate change.');
  process.exit(1);
}
const entry = entryChunkTotal(sizes);
if (entry !== null) {
  console.log(`bundle: ${entry.bytes} bytes across ${entry.count} entry chunks (first paint)`);
}
console.log(
  `bundle: ${total} bytes across ${sizes.length} chunks, largest ${
    Math.max(...sizes.map((file) => file.bytes))
  } - within budget`,
);
