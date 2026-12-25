// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/** Shared vocabulary and pure helpers for the knowledge workspace screens. */

import { isFailure, type Failure, type KbSearchView } from '../../../api/api';

export const MODES = ['VECTOR', 'FULLTEXT', 'HYBRID'] as const;
export type Mode = (typeof MODES)[number];
export const DEFAULT_DATASET_ID = '00000000-0000-0000-0000-000000000001';
export const CHUNK_CHARS = 600;
export const MAX_FILE_BYTES = 1024 * 1024;
export const SAMPLE_KEYS = ['kb.bench.sample1', 'kb.bench.sample2', 'kb.bench.sample3'] as const;

export type DatasetBody = {
  name: string;
  description?: string | null;
  topK?: number;
  scoreThreshold?: number;
};

export type ImportValues = {
  datasetId: string;
  title: string;
  sourceType: string;
  sourceRef?: string;
  content?: string;
};

export type MergedHit = {
  key: string;
  rank: number;
  content: string;
  title: string;
  heading: string | null;
  scores: Partial<Record<Mode, number>>;
  best: number;
};

/** Merges the three retrieval modes' hits by document/ordinal, ranks by best score and keeps each mode's score. */
export function mergeBenchHits(
  results: Partial<Record<Mode, KbSearchView | Failure>>,
): MergedHit[] {
  const merged = new Map<string, MergedHit>();
  for (const mode of MODES) {
    const result = results[mode];
    if (result === undefined || isFailure(result)) {
      continue;
    }
    for (const hit of result.hits) {
      const key = `${hit.documentId}-${hit.ordinal}`;
      const row = merged.get(key) ?? {
        key,
        rank: 0,
        content: hit.content,
        title: hit.title,
        heading: hit.heading,
        scores: {},
        best: 0,
      };
      row.scores[mode] = hit.score;
      row.best = Math.max(row.best, hit.score);
      merged.set(key, row);
    }
  }
  return [...merged.values()]
    .sort((left, right) => right.best - left.best)
    .map((row, index) => ({ ...row, rank: index + 1 }));
}
