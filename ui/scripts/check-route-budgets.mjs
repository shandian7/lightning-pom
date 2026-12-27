#!/usr/bin/env node
// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * Per-route first-paint JavaScript budget gate.
 *
 * `check-bundle-size.mjs` watches the sum of all chunks and the largest single chunk; neither sees a
 * route accidentally pulling a 387 KB ECharts vendor chunk or a 337 KB terminal chunk into its own
 * first paint while the total stays unchanged. This gate reads the entry and route closures that
 * `scripts/bundle-report.ts` records during `pnpm build` and compares each against a committed
 * baseline with 3% headroom. Adding a route or breaking a lazy split is a deliberate change to that
 * baseline, not a silent pass.
 */
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const REPORT = fileURLToPath(new URL('../reports/bundle-report.json', import.meta.url));
const BASELINE = fileURLToPath(new URL('./route-budget-baseline.json', import.meta.url));

export function evaluateBudgets(report, baseline) {
  const failures = [];
  if (report.schema !== 1) {
    failures.push(`unsupported bundle report schema: ${report.schema}`);
    return { failures, checked: 0 };
  }
  const entry = baseline.entry?.budgetBytes;
  if (typeof entry !== 'number') {
    failures.push('baseline has no entry.budgetBytes');
  } else if (report.entry.bytes > entry) {
    failures.push(`entry first paint: ${report.entry.bytes} bytes > budget ${entry}`);
  }

  const reportRoutes = Object.keys(report.routes);
  const baselineRoutes = Object.keys(baseline.routes ?? {});
  for (const route of baselineRoutes) {
    const measured = report.routes[route];
    const budget = baseline.routes[route].budgetBytes;
    if (!measured) {
      failures.push(`route ${route} disappeared from the build (lazy split lost or renamed)`);
      continue;
    }
    if (typeof budget !== 'number') {
      failures.push(`route ${route} has no budgetBytes in the baseline`);
      continue;
    }
    if (measured.firstPaintJs > budget) {
      failures.push(`route ${route}: ${measured.firstPaintJs} bytes > budget ${budget}`);
    }
  }
  for (const route of reportRoutes) {
    if (!baseline.routes?.[route]) {
      failures.push(`new route ${route} has no budget row; measure it and update route-budget-baseline.json`);
    }
  }
  return { failures, checked: baselineRoutes.length + 1 };
}

export function main() {
  let report;
  let baseline;
  try {
    report = JSON.parse(readFileSync(REPORT, 'utf8'));
    baseline = JSON.parse(readFileSync(BASELINE, 'utf8'));
  } catch (error) {
    console.error(`route budget gate cannot read its inputs (run \`pnpm build\` first): ${error.message}`);
    return 1;
  }
  const { failures, checked } = evaluateBudgets(report, baseline);
  if (failures.length > 0) {
    console.error('Route first-paint budget exceeded:');
    for (const line of failures) {
      console.error(`  ${line}`);
    }
    console.error('\nAudit the chunk owners in ui/reports/bundle-visualizer.html before raising a budget.');
    return 1;
  }
  const worst = Object.entries(report.routes).sort(
    (a, b) =>
      b[1].firstPaintJs / baseline.routes[b[0]].budgetBytes -
      a[1].firstPaintJs / baseline.routes[a[0]].budgetBytes,
  )[0];
  console.log(
    `route budgets: entry ${report.entry.bytes}/${baseline.entry.budgetBytes} bytes; ` +
      `${checked - 1} routes within budget; tightest ${worst[0]} ` +
      `${worst[1].firstPaintJs}/${baseline.routes[worst[0]].budgetBytes} bytes`,
  );
  return 0;
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  process.exitCode = main();
}
