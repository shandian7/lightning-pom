// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import assert from 'node:assert/strict';
import test from 'node:test';
import { evaluateBudgets } from './check-route-budgets.mjs';

const report = {
  schema: 1,
  entry: { bytes: 1000 },
  routes: {
    Home: { firstPaintJs: 1500 },
    Assets: { firstPaintJs: 2000 },
  },
};

const baseline = {
  entry: { budgetBytes: 1100 },
  routes: {
    Home: { budgetBytes: 1600 },
    Assets: { budgetBytes: 2100 },
  },
};

test('accepts a report whose entry and every route fit the baseline', () => {
  assert.deepEqual(evaluateBudgets(report, baseline), { failures: [], checked: 3 });
});

test('fails when a route pulls an extra vendor chunk into its first paint', () => {
  const grown = structuredClone(report);
  grown.routes.Assets.firstPaintJs = 2500;
  const { failures } = evaluateBudgets(grown, baseline);
  assert.equal(failures.length, 1);
  assert.match(failures[0], /route Assets: 2500 bytes > budget 2100/);
});

test('fails when the entry first paint grows past its budget', () => {
  const grown = structuredClone(report);
  grown.entry.bytes = 1200;
  const { failures } = evaluateBudgets(grown, baseline);
  assert.equal(failures.length, 1);
  assert.match(failures[0], /entry first paint: 1200 bytes > budget 1100/);
});

test('fails when a lazy route disappears or a new one appears without a baseline row', () => {
  const missing = structuredClone(report);
  delete missing.routes.Home;
  missing.routes.Pipelines = { firstPaintJs: 1800 };
  const { failures } = evaluateBudgets(missing, baseline);
  assert.equal(failures.length, 2);
  assert.match(failures[0], /route Home disappeared/);
  assert.match(failures[1], /new route Pipelines has no budget row/);
});
