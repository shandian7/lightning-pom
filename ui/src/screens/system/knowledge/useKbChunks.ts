// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useMemo, useState } from 'react';
import {
  isFailure,
  listKbChunks,
  type Failure,
  type KbChunkView,
  type KbDocumentView,
} from '../../../api/api';

/** The chunks drawer: which document is open, its chunks, the filter text and the read failure hook. */
export function useKbChunks(onReadFailure: (failure: Failure | null) => void) {
  const [chunksFor, setChunksFor] = useState<KbDocumentView | null>(null);
  const [chunks, setChunks] = useState<KbChunkView[]>([]);
  const [chunksLoading, setChunksLoading] = useState(false);
  const [chunkQuery, setChunkQuery] = useState('');

  const openChunks = useCallback(
    async (document: KbDocumentView) => {
      setChunksFor(document);
      setChunkQuery('');
      setChunksLoading(true);
      const answer = await listKbChunks(document.id);
      setChunksLoading(false);
      if (isFailure(answer)) {
        setChunks([]);
        onReadFailure(answer);
        return;
      }
      setChunks(answer);
    },
    [onReadFailure],
  );

  const filteredChunks = useMemo(() => {
    const needle = chunkQuery.trim().toLowerCase();
    if (needle.length === 0) {
      return chunks;
    }
    return chunks.filter(
      (chunk) =>
        (chunk.heading ?? '').toLowerCase().includes(needle) ||
        chunk.content.toLowerCase().includes(needle),
    );
  }, [chunkQuery, chunks]);

  return {
    chunksFor,
    closeChunks: useCallback(() => setChunksFor(null), []),
    chunks,
    chunksLoading,
    chunkQuery,
    setChunkQuery,
    openChunks,
    filteredChunks,
  };
}
