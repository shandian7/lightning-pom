#!/usr/bin/env node
// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * Playwright visual regression gate on a hermetic server.
 *
 * Three deterministic views of the sign-in gate (Chinese, lazy-loaded English, pseudo-localised)
 * are captured with animations off and a fixed pointer position, then compared pixel-by-pixel
 * against committed baselines in `ui/visual-baselines/` using `pixelmatch`. Reports and diff
 * overlays go to the gitignored `ui/reports/visual/`. `--update` refreshes baselines after a
 * deliberate visual change has been reviewed.
 */
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { PNG } from 'pngjs';
import pixelmatch from 'pixelmatch';
import { chromium } from 'playwright-core';
import { findChromeExecutable } from './chrome-executable.mjs';
import { startHermeticServer } from './hermetic-server.mjs';

const ROOT = fileURLToPath(new URL('..', import.meta.url));
const BASELINE_DIR = join(ROOT, 'visual-baselines');
const REPORT_DIR = join(ROOT, 'reports/visual');
const BUDGETS_FILE = join(ROOT, 'scripts/visual-budgets.json');

export const VIEWPORT = { width: 1280, height: 800, deviceScaleFactor: 1 };

export const SCENARIOS = [
  { name: 'login-zh', locale: 'zh', query: '' },
  { name: 'login-en', locale: 'en', query: '' },
  { name: 'login-pseudo', locale: 'zh', query: '?pseudo=1' },
];

/** Pixel-diffs two PNG buffers. Dimension mismatch is a hard difference of the whole frame. */
export function diffPngBuffers(actualBuffer, expectedBuffer, threshold = 0.1) {
  const actual = PNG.sync.read(actualBuffer);
  const expected = PNG.sync.read(expectedBuffer);
  if (actual.width !== expected.width || actual.height !== expected.height) {
    return {
      dimensionMismatch: true,
      width: actual.width,
      height: actual.height,
      expectedWidth: expected.width,
      expectedHeight: expected.height,
      totalPixels: actual.width * actual.height,
      diffPixels: actual.width * actual.height,
      diffImage: null,
    };
  }
  const diffImage = new PNG({ width: actual.width, height: actual.height });
  const diffPixels = pixelmatch(
    expected.data,
    actual.data,
    diffImage.data,
    actual.width,
    actual.height,
    { threshold },
  );
  return {
    dimensionMismatch: false,
    width: actual.width,
    height: actual.height,
    totalPixels: actual.width * actual.height,
    diffPixels,
    diffImage,
  };
}

/** Pure budget evaluator: unit-tested in `pnpm check` without launching a browser. */
export function evaluateVisualResults(results, budgets) {
  const failures = [];
  const threshold = typeof budgets?.pixelThreshold === 'number' ? budgets.pixelThreshold : 0.1;
  for (const result of results) {
    const maxRatio = budgets?.scenarios?.[result.name]?.maxDiffRatio;
    if (typeof maxRatio !== 'number') {
      failures.push(`${result.name}: no visual budget entry`);
      continue;
    }
    if (result.missingBaseline) {
      failures.push(`${result.name}: baseline missing (run pnpm test:visual:update)`);
      continue;
    }
    if (result.dimensionMismatch) {
      failures.push(
        `${result.name}: size ${result.width}x${result.height} != baseline ${result.expectedWidth}x${result.expectedHeight}`,
      );
      continue;
    }
    const ratio = result.totalPixels === 0 ? 1 : result.diffPixels / result.totalPixels;
    if (ratio > maxRatio) {
      failures.push(
        `${result.name}: ${result.diffPixels} differing pixels (${(ratio * 100).toFixed(3)}%) > allowed ${(maxRatio * 100).toFixed(3)}%`,
      );
    }
  }
  void threshold;
  return { failures, checked: results.length };
}

async function captureScenarios(browser, baseUrl) {
  const shots = [];
  for (const scenario of SCENARIOS) {
    const context = await browser.newContext({
      viewport: { width: VIEWPORT.width, height: VIEWPORT.height },
      deviceScaleFactor: VIEWPORT.deviceScaleFactor,
      locale: scenario.locale === 'en' ? 'en-US' : 'zh-CN',
      reducedMotion: 'reduce',
    });
    await context.addInitScript((locale) => {
      window.localStorage.setItem('lightningpom:v1:locale', locale);
      window.localStorage.removeItem('lightningpom:v1:pseudo');
    }, scenario.locale);
    const page = await context.newPage();
    await page.goto(`${baseUrl}/${scenario.query}`, { waitUntil: 'networkidle' });
    await page.locator('input[autocomplete="username"]').waitFor({ state: 'visible', timeout: 20_000 });
    if (scenario.locale === 'en') {
      await page.waitForFunction(() => document.documentElement.lang === 'en', null, { timeout: 10_000 });
    }
    await page.evaluate(() => document.fonts.ready);
    await page.mouse.move(0, 0);
    await page.waitForTimeout(300);
    const buffer = await page.screenshot({
      fullPage: false,
      animations: 'disabled',
      caret: 'hide',
      scale: 'css',
      type: 'png',
    });
    shots.push({ name: scenario.name, buffer });
    await context.close();
  }
  return shots;
}

export async function main(argv = process.argv.slice(2)) {
  const update = argv.includes('--update');
  const chromePath = findChromeExecutable();
  if (chromePath === null) {
    console.error('visual gate: no local Chrome/Chromium executable found (set LIGHTNINGPOM_E2E_CHROME)');
    return 1;
  }
  const budgets = JSON.parse(readFileSync(BUDGETS_FILE, 'utf8'));
  const server = await startHermeticServer();
  const browser = await chromium.launch({
    executablePath: chromePath,
    headless: true,
    args: ['--no-sandbox', '--disable-gpu', '--font-render-hinting=none'],
  });
  try {
    const shots = await captureScenarios(browser, server.url);
    mkdirSync(REPORT_DIR, { recursive: true });
    if (update) {
      mkdirSync(BASELINE_DIR, { recursive: true });
      for (const shot of shots) {
        writeFileSync(join(BASELINE_DIR, `${shot.name}.png`), shot.buffer);
        console.log(`visual baseline written: ${shot.name}.png`);
      }
      return 0;
    }
    const results = [];
    for (const shot of shots) {
      const path = join(BASELINE_DIR, `${shot.name}.png`);
      let expected;
      try {
        expected = readFileSync(path);
      } catch {
        results.push({ name: shot.name, missingBaseline: true, diffPixels: 0, totalPixels: 1 });
        continue;
      }
      const diff = diffPngBuffers(shot.buffer, expected, budgets.pixelThreshold ?? 0.1);
      results.push({
        name: shot.name,
        diffPixels: diff.diffPixels,
        totalPixels: diff.totalPixels,
        dimensionMismatch: diff.dimensionMismatch,
        width: diff.width,
        height: diff.height,
        expectedWidth: diff.expectedWidth,
        expectedHeight: diff.expectedHeight,
      });
      writeFileSync(join(REPORT_DIR, `${shot.name}.actual.png`), shot.buffer);
      if (diff.diffImage !== null && diff.diffPixels > 0) {
        writeFileSync(join(REPORT_DIR, `${shot.name}.diff.png`), PNG.sync.write(diff.diffImage));
      }
    }
    const { failures, checked } = evaluateVisualResults(results, budgets);
    for (const result of results) {
      if (!result.missingBaseline && !result.dimensionMismatch) {
        console.log(
          `visual ${result.name}: diff ${result.diffPixels}/${result.totalPixels} px (${((result.diffPixels / result.totalPixels) * 100).toFixed(4)}%)`,
        );
      }
    }
    if (failures.length > 0) {
      console.error('Visual regression gate failed (see ui/reports/visual/):');
      for (const line of failures) console.error(`  ${line}`);
      return 1;
    }
    console.log(`visual gate passed: ${checked} baselines within pixel budgets`);
    return 0;
  } finally {
    await browser.close();
    await server.close();
  }
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  main().then((code) => process.exit(code), (error) => {
    console.error(error);
    process.exit(1);
  });
}
