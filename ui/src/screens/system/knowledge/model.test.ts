// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { describe, expect, it } from 'vitest';
import type { Failure, KbSearchView } from '../../../api/api';
import { mergeBenchHits } from './model';

function hit(documentId: string, ordinal: number, score: number, content = 'text') {
  return {
    documentId,
    ordinal,
    score,
    content,
    title: 'Title',
    heading: null,
  } as KbSearchView['hits'][number];
}

describe('mergeBenchHits', () => {
  it('merges modes by document and ordinal, keeps scores and ranks by best score', () => {
    const failure: Failure = {
      kind: 'unreachable',
      code: null,
      message: { key: 'failure.unreachable' },
    };
    const merged = mergeBenchHits({
      VECTOR: { hits: [hit('d1', 0, 0.4), hit('d2', 1, 0.9)], tookMillis: 10 } as KbSearchView,
      FULLTEXT: { hits: [hit('d1', 0, 0.7)], tookMillis: 5 } as KbSearchView,
      HYBRID: failure,
    });

    expect(merged.map((item) => [item.key, item.rank, item.best])).toEqual([
      ['d2-1', 1, 0.9],
      ['d1-0', 2, 0.7],
    ]);
    expect(merged[1]?.scores).toEqual({ VECTOR: 0.4, FULLTEXT: 0.7 });
  });

  it('returns an empty list when every mode failed or is absent', () => {
    expect(mergeBenchHits({})).toEqual([]);
  });
});
