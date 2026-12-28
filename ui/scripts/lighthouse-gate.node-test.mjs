// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { evaluateLighthouseBudgets, extractVitals } from './lighthouse-gate.mjs';

const lhr = (lcp, tbt, cls) => ({
  finalUrl: 'http://127.0.0.1:1/',
  audits: {
    'largest-contentful-paint': { numericValue: lcp },
    'total-blocking-time': { numericValue: tbt },
    'cumulative-layout-shift': { numericValue: cls },
  },
});

const budgets = { maxLcpMs: 2000, maxTbtMs: 200, maxCls: 0.02 };

describe('Lighthouse budget gate', () => {
  it('passes vitals inside every budget', () => {
    const out = evaluateLighthouseBudgets(lhr(1200, 50, 0.001), budgets);
    assert.deepEqual(out.failures, []);
    assert.deepEqual(out.vitals, { lcpMs: 1200, tbtMs: 50, cls: 0.001 });
  });

  it('fails LCP above the budget even when other metrics pass', () => {
    const out = evaluateLighthouseBudgets(lhr(2400, 20, 0), budgets);
    assert.equal(out.failures.length, 1);
    assert.ok(out.failures[0].startsWith('lcpMs'));
  });

  it('fails TBT above the budget', () => {
    const out = evaluateLighthouseBudgets(lhr(500, 350, 0), budgets);
    assert.ok(out.failures.some((f) => f.startsWith('tbtMs')));
  });

  it('fails CLS above the budget', () => {
    const out = evaluateLighthouseBudgets(lhr(500, 20, 0.25), budgets);
    assert.ok(out.failures.some((f) => f.startsWith('cls')));
  });

  it('fails closed when a metric is missing or result incomplete', () => {
    const broken = lhr(500, 20, 0.001);
    delete broken.audits['total-blocking-time'];
    const out = evaluateLighthouseBudgets(broken, budgets);
    assert.ok(out.failures.some((f) => f.includes('tbtMs metric missing')));
    assert.equal(extractVitals({}).lcpMs, null);
  });
});
