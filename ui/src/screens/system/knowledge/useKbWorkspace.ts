// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  deleteKbDocument,
  isFailure,
  listKbDatasets,
  listKbDocuments,
  type Failure,
  type KbDatasetView,
  type KbDocumentView,
  type Page,
} from '../../../api/api';

/** Dataset selection, the paged document table and the document delete action. */
export function useKbWorkspace(
  onReadFailure: (failure: Failure | null) => void,
  onWriteFailure: (failure: Failure | null) => void,
) {
  const [datasets, setDatasets] = useState<KbDatasetView[]>([]);
  const [datasetsLoading, setDatasetsLoading] = useState(true);
  const [selected, setSelected] = useState('');
  const [page, setPage] = useState<Page<KbDocumentView> | null>(null);
  const [current, setCurrent] = useState(1);
  const [loading, setLoading] = useState(false);
  const [failure, setFailure] = useState<Failure | null>(null);

  const activeDatasets = useMemo(
    () => datasets.filter((item) => item.status === 'ACTIVE'),
    [datasets],
  );
  const selectedDataset = useMemo(
    () => activeDatasets.find((item) => item.id === selected) ?? null,
    [activeDatasets, selected],
  );

  const loadDatasets = useCallback(async () => {
    setDatasetsLoading(true);
    const answer = await listKbDatasets();
    setDatasetsLoading(false);
    if (isFailure(answer)) {
      setFailure(answer);
      onReadFailure(answer);
      return;
    }
    setDatasets(answer);
    setSelected((value) => {
      if (value && answer.some((item) => item.id === value && item.status === 'ACTIVE')) {
        return value;
      }
      return answer.find((item) => item.status === 'ACTIVE')?.id ?? '';
    });
    onReadFailure(null);
  }, [onReadFailure]);

  const loadDocuments = useCallback(
    async (pageNumber: number, datasetId: string) => {
      if (!datasetId) {
        setPage(null);
        return;
      }
      setLoading(true);
      const answer = await listKbDocuments(pageNumber, DEFAULT_PAGE_SIZE, datasetId);
      setLoading(false);
      if (isFailure(answer)) {
        setFailure(answer);
        onReadFailure(answer);
        return;
      }
      setFailure(null);
      onReadFailure(null);
      setPage(answer);
      setCurrent(pageNumber);
    },
    [onReadFailure],
  );

  useEffect(() => {
    void loadDatasets();
  }, [loadDatasets]);

  const removeDocument = useCallback(
    async (id: string) => {
      const answer = await deleteKbDocument(id);
      if (answer !== true) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      await loadDocuments(current, selected);
    },
    [current, loadDocuments, onWriteFailure, selected],
  );

  return {
    datasets,
    datasetsLoading,
    selected,
    setSelected,
    page,
    current,
    loading,
    failure,
    clearFailure: useCallback(() => setFailure(null), []),
    activeDatasets,
    selectedDataset,
    loadDatasets,
    loadDocuments,
    removeDocument,
  };
}
