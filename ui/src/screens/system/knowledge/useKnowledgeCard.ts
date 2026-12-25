// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useEffect } from 'react';
import { useReport } from '../../../components/FailureReporter';
import { usePermissions } from '../../../permissions/PermissionProvider';
import { useKbBench } from './useKbBench';
import { useKbColumns } from './kbColumns';
import { useKbChunks } from './useKbChunks';
import { useKbDatasetsAdmin } from './useKbDatasetsAdmin';
import { useKbHighlight } from './useKbHighlight';
import { useKbImport } from './useKbImport';
import { useKbWorkspace } from './useKbWorkspace';

/** Composes the knowledge workspace's reads, drawers and columns; the card only lays them out. */
export function useKnowledgeCard() {
  const canManage = usePermissions().can('MANAGE_KB');
  const onReadFailure = useReport('kb.documents');
  const onWriteFailure = useReport('kb.documents-write');

  const workspace = useKbWorkspace(onReadFailure, onWriteFailure);
  const { highlighted, flashRow } = useKbHighlight();
  const upload = useKbImport({
    selected: workspace.selected,
    setSelected: workspace.setSelected,
    loadDocuments: workspace.loadDocuments,
    flashRow,
    onWriteFailure,
  });
  const admin = useKbDatasetsAdmin({
    loadDatasets: workspace.loadDatasets,
    onWriteFailure,
    setSelected: workspace.setSelected,
    openImportForNewDataset: upload.openImportForNewDataset,
  });
  const bench = useKbBench(workspace.selected);
  const chunks = useKbChunks(onReadFailure);

  const { loadDocuments } = workspace;
  const { resetResults } = bench;
  useEffect(() => {
    void loadDocuments(1, workspace.selected);
    resetResults();
  }, [loadDocuments, resetResults, workspace.selected]);

  const columns = useKbColumns({
    canManage,
    openChunks: async (row) => {
      await chunks.openChunks(row);
    },
    removeDocument: workspace.removeDocument,
    openDatasetModal: admin.openDatasetModal,
    archiveDataset: admin.archiveDataset,
    results: bench.results,
  });

  return {
    canManage,
    ...workspace,
    highlighted,
    ...upload,
    ...admin,
    ...bench,
    ...chunks,
    ...columns,
  };
}

export type KnowledgeCardModel = ReturnType<typeof useKnowledgeCard>;
