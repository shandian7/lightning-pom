// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { App as AntApp, Form } from 'antd';
import {
  useCallback,
  useMemo,
  useRef,
  useState,
  type Dispatch,
  type DragEvent,
  type SetStateAction,
} from 'react';
import { ingestKbDocument, isFailure, type Failure } from '../../../api/api';
import { t } from '../../../i18n/i18n';
import { CHUNK_CHARS, MAX_FILE_BYTES, type ImportValues } from './model';

/** The document import drawer: form/file state, drag-drop validation and the ingest submission. */
export function useKbImport(options: {
  selected: string;
  setSelected: Dispatch<SetStateAction<string>>;
  loadDocuments: (pageNumber: number, datasetId: string) => Promise<void>;
  flashRow: (id: string) => void;
  onWriteFailure: (failure: Failure | null) => void;
}) {
  const { message } = AntApp.useApp();
  const [importOpen, setImportOpen] = useState(false);
  const [importForm] = Form.useForm<ImportValues>();
  const [importBusy, setImportBusy] = useState(false);
  const [file, setFile] = useState<{ name: string; size: number; text: string } | null>(null);
  const [fileError, setFileError] = useState<string | null>(null);
  const [reading, setReading] = useState(false);
  const [dragActive, setDragActive] = useState(false);
  const fileInputRef = useRef<HTMLInputElement>(null);
  const importContent = Form.useWatch('content', importForm) ?? '';
  const importText = file?.text ?? importContent;
  const { selected, setSelected, loadDocuments, flashRow, onWriteFailure } = options;

  const estimatedChunks = useMemo(
    () =>
      importText.trim().length === 0 ? 0 : Math.max(1, Math.ceil(importText.length / CHUNK_CHARS)),
    [importText],
  );

  const closeImport = useCallback(() => setImportOpen(false), []);
  const clearFile = useCallback(() => setFile(null), []);
  const removeFile = useCallback(() => {
    setFile(null);
    importForm.setFieldsValue({ title: '', sourceRef: '' });
  }, [importForm]);

  const openImportForNewDataset = useCallback(
    (datasetId: string) => {
      importForm.setFieldsValue({ datasetId, sourceType: 'SOP' });
      setFile(null);
      setFileError(null);
      setImportOpen(true);
    },
    [importForm],
  );

  const openImport = useCallback(() => {
    importForm.resetFields();
    importForm.setFieldsValue({ datasetId: selected, sourceType: 'SOP' });
    setFile(null);
    setFileError(null);
    setImportOpen(true);
  }, [importForm, selected]);

  const readFile = useCallback(
    async (picked: File) => {
      setFileError(null);
      if (picked.size > MAX_FILE_BYTES) {
        setFile(null);
        setFileError(t('kb.ingest.fileTooLarge'));
        return;
      }
      if (!/\.(txt|md)$/i.test(picked.name)) {
        setFile(null);
        setFileError(t('kb.import.support'));
        return;
      }
      setReading(true);
      try {
        const text = await picked.text();
        setFile({ name: picked.name, size: picked.size, text });
        importForm.setFieldsValue({
          title: picked.name.replace(/\.(txt|md)$/i, ''),
          sourceRef: picked.name,
        });
      } catch {
        setFile(null);
        setFileError(t('kb.import.support'));
      } finally {
        setReading(false);
      }
    },
    [importForm],
  );

  const onDrop = useCallback(
    (event: DragEvent<HTMLButtonElement>) => {
      event.preventDefault();
      setDragActive(false);
      const picked = event.dataTransfer.files?.[0];
      if (picked) {
        void readFile(picked);
      }
    },
    [readFile],
  );

  const ingest = useCallback(
    async (values: ImportValues) => {
      const content = file?.text ?? values.content ?? '';
      if (content.trim().length === 0) {
        importForm.setFields([{ name: 'content', errors: [t('kb.column.content')] }]);
        return;
      }
      setImportBusy(true);
      const answer = await ingestKbDocument({
        datasetId: values.datasetId,
        title: values.title.trim(),
        sourceType: values.sourceType,
        sourceRef: values.sourceRef?.trim() || file?.name || '',
        content,
      });
      setImportBusy(false);
      if (isFailure(answer)) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      message.success(t('kb.import.success', { count: answer.chunkCount }));
      setImportOpen(false);
      setSelected(values.datasetId);
      setFile(null);
      importForm.resetFields();
      await loadDocuments(1, values.datasetId);
      flashRow(answer.id);
    },
    [file, flashRow, importForm, loadDocuments, message, onWriteFailure, setSelected],
  );

  return {
    importOpen,
    importBusy,
    importForm,
    readFile,
    onDrop,
    clearFile,
    removeFile,
    dragActive,
    setDragActive,
    file,
    fileError,
    reading,
    fileInputRef,
    importText,
    estimatedChunks,
    openImport,
    openImportForNewDataset,
    closeImport,
    ingest,
  };
}
