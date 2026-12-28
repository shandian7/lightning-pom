#!/usr/bin/env node
// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * Lighthouse performance budget gate (LCP / TBT / CLS) on the hermetic console server.
 *
 * Uses the local Chrome binary through `chrome-launcher` and runs Lighthouse directly (no
 * `@lhci/cli` server or puppeteer download). Reports land in the gitignored `ui/reports/lighthouse/`;
 * budgets live in `scripts/lighthouse-budgets.json`. Thresholds are budgets on Core Web Vitals lab
 * proxies, not a score ranking, so a build that regresses main-thread work or layout shift fails.
 */
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import lighthouse from 'lighthouse';
import { launch } from 'chrome-launcher';
import { findChromeExecutable } from './chrome-executable.mjs';
import { startHermeticServer } from './hermetic-server.mjs';

const ROOT = fileURLToPath(new URL('..', import.meta.url));
const REPORT_DIR = join(ROOT, 'reports/lighthouse');
const BUDGETS_FILE = join(ROOT, 'scripts/lighthouse-budgets.json');

/** Extracts LCP (ms), TBT (ms) and CLS (unitless) from a Lighthouse result object. */
export function extractVitals(lhr) {
  const audits = lhr?.audits ?? {};
  const num = (key) => {
    const value = audits[key]?.numericValue;
    return typeof value === 'number' && Number.isFinite(value) ? value : null;
  };
  return {
    lcpMs: num('largest-contentful-paint'),
    tbtMs: num('total-blocking-time'),
    cls: num('cumulative-layout-shift'),
  };
}

/** Pure budget evaluator, unit-tested in `pnpm check` without launching Chrome. */
export function evaluateLighthouseBudgets(lhr, budgets) {
  const vitals = extractVitals(lhr);
  const failures = [];
  if (!lhr || typeof lhr.finalUrl !== 'string') {
    failures.push('Lighthouse result is missing finalUrl');
  }
  for (const [key, budgetKey] of [['lcpMs', 'maxLcpMs'], ['tbtMs', 'maxTbtMs'], ['cls', 'maxCls']]) {
    const value = vitals[key];
    const budget = budgets?.[budgetKey];
    if (typeof budget !== 'number') {
      failures.push(`missing budget ${budgetKey}`);
    } else if (value === null || value === undefined) {
      failures.push(`${key} metric missing from Lighthouse audits`);
    } else if (value > budget) {
      failures.push(`${key} ${value.toFixed(2)} exceeds budget ${budget}`);
    }
  }
  return { failures, vitals };
}

export async function runLighthouse(options = {}) {
  const chromePath = findChromeExecutable();
  if (chromePath === null) {
    throw new Error('Lighthouse gate: no local Chrome/Chromium found (set CHROME_PATH)');
  }
  const budgets = options.budgets ?? JSON.parse(readFileSync(BUDGETS_FILE, 'utf8'));
  const server = await startHermeticServer();
  const chrome = await launch({
    chromePath,
    chromeFlags: [
      '--headless=new',
      '--no-sandbox',
      '--disable-gpu',
      '--disable-dev-shm-usage',
      '--disable-background-networking',
      '--no-first-run',
    ],
  });
  try {
    const targetUrl = `${server.url}/${budgets.query ?? ''}`;
    const result = await lighthouse(targetUrl, {
      port: chrome.port,
      output: ['json', 'html'],
      logLevel: 'error',
      onlyCategories: ['performance'],
      formFactor: 'desktop',
      screenEmulation: { mobile: false, width: 1280, height: 800, deviceScaleFactor: 1 },
      throttlingMethod: 'simulate',
      throttling: {
        rttMs: budgets.rttMs ?? 40,
        throughputKbps: budgets.throughputKbps ?? 10240,
        cpuSlowdownMultiplier: budgets.cpuSlowdownMultiplier ?? 1,
      },
    });
    const lhr = result.lhr;
    mkdirSync(REPORT_DIR, { recursive: true });
    writeFileSync(join(REPORT_DIR, 'lhr.json'), JSON.stringify(lhr, null, 2));
    writeFileSync(join(REPORT_DIR, 'lhr.html'), result.report[1] ?? '');
    return { lhr, targetUrl, budgets };
  } finally {
    await chrome.kill();
    await server.close();
  }
}

export async function main() {
  try {
    const { lhr, budgets, targetUrl } = await runLighthouse();
    const { failures, vitals } = evaluateLighthouseBudgets(lhr, budgets);
    console.log(
      `lighthouse vitals: LCP ${vitals.lcpMs?.toFixed(0)}ms (max ${budgets.maxLcpMs}), TBT ${vitals.tbtMs?.toFixed(0)}ms (max ${budgets.maxTbtMs}), CLS ${vitals.cls?.toFixed(4)} (max ${budgets.maxCls})`,
    );
    console.log(`lighthouse url: ${targetUrl}; reports in ui/reports/lighthouse/`);
    if (failures.length > 0) {
      console.error('Lighthouse budget gate failed:');
      for (const line of failures) console.error(`  ${line}`);
      return 1;
    }
    return 0;
  } catch (error) {
    console.error(`Lighthouse gate error: ${error instanceof Error ? error.message : String(error)}`);
    return 1;
  }
}

if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url) {
  main().then((code) => process.exit(code));
}
