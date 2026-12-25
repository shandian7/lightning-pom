// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useMemo, useState } from 'react';
import { searchKb, type Failure, type KbSearchView } from '../../../api/api';
import { MODES, mergeBenchHits, type MergedHit, type Mode } from './model';

/** Cross-mode retrieval benchmark state and the merged hit list it feeds. */
export function useKbBench(selected: string) {
  const [benchOpen, setBenchOpen] = useState(false);
  const [query, setQuery] = useState('');
  const [topK, setTopK] = useState(5);
  const [results, setResults] = useState<Partial<Record<Mode, KbSearchView | Failure>>>({});
  const [searching, setSearching] = useState(false);

  const resetResults = useCallback(() => setResults({}), []);

  const runBench = useCallback(
    async (sample?: string) => {
      const text = (sample ?? query).trim();
      if (text.length === 0) {
        return;
      }
      setQuery(text);
      setSearching(true);
      const answers = await Promise.all(
        MODES.map((mode) => searchKb(text, mode, topK, selected || null)),
      );
      setSearching(false);
      setResults(
        Object.fromEntries(MODES.map((mode, index) => [mode, answers[index]])) as Partial<
          Record<Mode, KbSearchView | Failure>
        >,
      );
    },
    [query, selected, topK],
  );

  const mergedHits = useMemo<MergedHit[]>(() => mergeBenchHits(results), [results]);

  return {
    benchOpen,
    setBenchOpen,
    query,
    setQuery,
    topK,
    setTopK,
    results,
    searching,
    runBench,
    mergedHits,
    resetResults,
  };
}
