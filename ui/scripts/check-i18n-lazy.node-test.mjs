// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { evaluateEnglishCatalogSplit } from './check-i18n-lazy.mjs';

const base = () => ({
  schema: 1,
  entry: { chunks: ['assets/index-a.js'], bytes: 10 },
  routes: { Builds: { chunks: ['assets/Builds-b.js'] } },
  chunks: [
    { fileName: 'assets/index-a.js', bytes: 100, isEntry: true, entryShared: false, routes: [], imports: [] },
    { fileName: 'assets/Builds-b.js', bytes: 100, isEntry: false, entryShared: false, routes: ['Builds'], imports: [] },
    { fileName: 'assets/catalog-en-c.js', bytes: 50000, isEntry: false, entryShared: false, routes: [], imports: [] },
  ],
});

describe('i18n lazy catalog gate', () => {
  it('passes when the English catalog is only dynamically imported', () => {
    const r = evaluateEnglishCatalogSplit(base());
    assert.deepEqual(r.failures, []);
    assert.deepEqual(r.englishChunks, ['assets/catalog-en-c.js']);
  });

  it('rejects an English catalog folded into the entry closure', () => {
    const r = base();
    r.entry.chunks.push('assets/catalog-en-c.js');
    assert.ok(evaluateEnglishCatalogSplit(r).failures.length >= 1);
  });

  it('rejects a static import of the English catalog from shared code', () => {
    const r = base();
    r.chunks[0].imports.push('assets/catalog-en-c.js');
    assert.ok(
      evaluateEnglishCatalogSplit(r).failures.some((f) => f.includes('statically imports')),
    );
  });

  it('rejects a missing English chunk', () => {
    const r = base();
    r.chunks = r.chunks.slice(0, 2);
    assert.ok(evaluateEnglishCatalogSplit(r).failures.some((f) => f.includes('not split out')));
  });

  it('rejects a route pulling the English catalog into its first paint', () => {
    const r = base();
    r.chunks[0].imports = [];
    r.routes.Builds.chunks.push('assets/catalog-en-c.js');
    assert.ok(evaluateEnglishCatalogSplit(r).failures.some((f) => f.includes('route Builds')));
  });
});
