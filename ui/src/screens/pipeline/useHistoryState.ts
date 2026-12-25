// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useState } from 'react';

type HistoryState<T> = {
  past: T[];
  present: T;
  future: T[];
};

export function useHistoryState<T>(initial: T) {
  const [state, setState] = useState<HistoryState<T>>({ past: [], present: initial, future: [] });

  const update = useCallback((next: T | ((current: T) => T)) => {
    setState((current) => {
      const value = typeof next === 'function' ? (next as (value: T) => T)(current.present) : next;
      if (Object.is(value, current.present)) return current;
      return {
        past: [...current.past, current.present].slice(-80),
        present: value,
        future: [],
      };
    });
  }, []);

  const undo = useCallback(() => {
    setState((current) => {
      const previous = current.past.at(-1);
      if (previous === undefined) return current;
      return {
        past: current.past.slice(0, -1),
        present: previous,
        future: [current.present, ...current.future],
      };
    });
  }, []);

  const redo = useCallback(() => {
    setState((current) => {
      const next = current.future[0];
      if (next === undefined) return current;
      return {
        past: [...current.past, current.present],
        present: next,
        future: current.future.slice(1),
      };
    });
  }, []);

  const reset = useCallback((value: T) => {
    setState({ past: [], present: value, future: [] });
  }, []);

  return {
    value: state.present,
    update,
    undo,
    redo,
    reset,
    canUndo: state.past.length > 0,
    canRedo: state.future.length > 0,
  };
}
