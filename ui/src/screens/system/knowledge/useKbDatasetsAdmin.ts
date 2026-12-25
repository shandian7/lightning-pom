// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { App as AntApp, Form } from 'antd';
import { useCallback, useState, type Dispatch, type SetStateAction } from 'react';
import {
  archiveKbDataset,
  createKbDataset,
  isFailure,
  updateKbDataset,
  type Failure,
  type KbDatasetView,
} from '../../../api/api';
import { t } from '../../../i18n/i18n';
import type { DatasetBody } from './model';

/** The dataset management drawer and create/edit modal. */
export function useKbDatasetsAdmin(options: {
  loadDatasets: () => Promise<void>;
  onWriteFailure: (failure: Failure | null) => void;
  setSelected: Dispatch<SetStateAction<string>>;
  openImportForNewDataset: (datasetId: string) => void;
}) {
  const { message } = AntApp.useApp();
  const [datasetsOpen, setDatasetsOpen] = useState(false);
  const [datasetModal, setDatasetModal] = useState(false);
  const [editingDataset, setEditingDataset] = useState<KbDatasetView | null>(null);
  const [datasetBusy, setDatasetBusy] = useState(false);
  const [datasetForm] = Form.useForm<DatasetBody>();
  const { loadDatasets, onWriteFailure, setSelected, openImportForNewDataset } = options;

  const openDatasetModal = useCallback(
    (dataset?: KbDatasetView) => {
      setEditingDataset(dataset ?? null);
      datasetForm.resetFields();
      datasetForm.setFieldsValue(
        dataset
          ? {
              name: dataset.name,
              description: dataset.description,
              topK: dataset.topK,
              scoreThreshold: dataset.scoreThreshold,
            }
          : { topK: 5, scoreThreshold: 0.3 },
      );
      setDatasetModal(true);
    },
    [datasetForm],
  );

  const saveDataset = useCallback(
    async (body: DatasetBody) => {
      setDatasetBusy(true);
      const editing = editingDataset;
      const answer = editing
        ? await updateKbDataset(editing.id, body)
        : await createKbDataset(body);
      setDatasetBusy(false);
      if (isFailure(answer)) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      setDatasetModal(false);
      setEditingDataset(null);
      message.success(t('kb.dataset.created'));
      await loadDatasets();
      if (!editing) {
        setSelected(answer.id);
        openImportForNewDataset(answer.id);
      }
    },
    [editingDataset, loadDatasets, message, onWriteFailure, openImportForNewDataset, setSelected],
  );

  const archiveDataset = useCallback(
    async (dataset: KbDatasetView) => {
      const answer = await archiveKbDataset(dataset.id);
      if (answer !== true) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      await loadDatasets();
    },
    [loadDatasets, onWriteFailure],
  );

  return {
    datasetsOpen,
    openDatasets: useCallback(() => setDatasetsOpen(true), []),
    closeDatasets: useCallback(() => setDatasetsOpen(false), []),
    datasetModal,
    editingDataset,
    datasetBusy,
    datasetForm,
    openDatasetModal,
    saveDataset,
    archiveDataset,
    closeDatasetModal: useCallback(() => setDatasetModal(false), []),
  };
}
