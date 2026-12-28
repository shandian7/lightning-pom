// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { PNG } from 'pngjs';
import { diffPngBuffers, evaluateVisualResults } from './visual-gate.mjs';

function solidPng(width, height, rgb) {
  const png = new PNG({ width, height });
  for (let i = 0; i < png.data.length; i += 4) {
    png.data[i] = rgb[0];
    png.data[i + 1] = rgb[1];
    png.data[i + 2] = rgb[2];
    png.data[i + 3] = 255;
  }
  return PNG.sync.write(png);
}

describe('visual regression budget and pixel diff evaluator', () => {
  it('finds zero difference for identical PNG buffers', () => {
    const png = solidPng(20, 10, [10, 20, 30]);
    const diff = diffPngBuffers(png, png);
    assert.equal(diff.dimensionMismatch, false);
    assert.equal(diff.diffPixels, 0);
    assert.equal(diff.totalPixels, 200);
  });

  it('flags a pixel change beyond the ratio budget', () => {
    const a = solidPng(20, 10, [0, 0, 0]);
    const b = solidPng(20, 10, [255, 255, 255]);
    const diff = diffPngBuffers(a, b);
    const { failures } = evaluateVisualResults(
      [{ name: 'login-zh', diffPixels: diff.diffPixels, totalPixels: diff.totalPixels }],
      { scenarios: { 'login-zh': { maxDiffRatio: 0.1 } } },
    );
    assert.equal(failures.length, 1);
  });

  it('passes a tiny difference inside the budget', () => {
    const { failures } = evaluateVisualResults(
      [{ name: 'login-zh', diffPixels: 5, totalPixels: 1_000_000 }],
      { scenarios: { 'login-zh': { maxDiffRatio: 0.0001 } } },
    );
    assert.deepEqual(failures, []);
  });

  it('fails hard on dimension mismatch or missing baseline', () => {
    const a = solidPng(20, 10, [0, 0, 0]);
    const b = solidPng(10, 10, [0, 0, 0]);
    const diff = diffPngBuffers(a, b);
    assert.equal(diff.dimensionMismatch, true);
    const out = evaluateVisualResults(
      [
        { name: 'login-en', dimensionMismatch: true, width: 20, height: 10, expectedWidth: 10, expectedHeight: 10, diffPixels: 200, totalPixels: 200 },
        { name: 'login-pseudo', missingBaseline: true, diffPixels: 0, totalPixels: 1 },
      ],
      { scenarios: { 'login-en': { maxDiffRatio: 1 }, 'login-pseudo': { maxDiffRatio: 1 } } },
    );
    assert.equal(out.failures.length, 2);
  });

  it('fails when a scenario has no budget entry', () => {
    const out = evaluateVisualResults(
      [{ name: 'unknown', diffPixels: 0, totalPixels: 100 }],
      { scenarios: {} },
    );
    assert.ok(out.failures[0].includes('no visual budget'));
  });
});
