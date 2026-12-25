// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useRef, useState } from 'react';
import {
  deleteAssetEntry,
  downloadAssetFile,
  isFailure,
  listAssetFiles,
  uploadAssetFile,
  type AssetExtractReport,
  type AssetFileEntry,
  type AssetListing,
  type AssetView,
  type AssetWritten,
  type Failure,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { usePermissions } from '../../permissions/PermissionProvider';
import { join } from './paths';

/** The asset-files screen's listing read, directory navigation, writes and entry-dialog state. */
export function useAssetFiles(asset: AssetView) {
  const permissions = usePermissions();
  // Reading the directory is READ_FILES; every write inside it is MANAGE_FILES (the same gate the server's
  // WriteAssetFileUseCase applies). A custom role may hold the read without the write, and it must not be
  // shown buttons that are guaranteed to answer 403.
  const canWrite = permissions.can('MANAGE_FILES');
  const onRead = useReport('asset-files');
  // Upload, download and delete are actions on the directory, not its answer: their refusals stay global.
  const onWrite = useReport('asset-files-write');
  const [listing, setListing] = useState<AssetListing | null>(null);
  const [readFailures, setReadFailures] = useState<{ listing?: Failure }>({});
  const [loading, setLoading] = useState(true);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [replaceExisting, setReplaceExisting] = useState(false);
  const [textPath, setTextPath] = useState<string | null>(null);
  const [newDirOpen, setNewDirOpen] = useState(false);
  const [renaming, setRenaming] = useState<AssetFileEntry | null>(null);
  const [chmodTarget, setChmodTarget] = useState<AssetFileEntry | null>(null);
  const [selected, setSelected] = useState<string[]>([]);
  const [extractTarget, setExtractTarget] = useState<AssetFileEntry | null>(null);
  const [compressOpen, setCompressOpen] = useState(false);
  // The table's paging is controlled here because a listing is one directory read whole: antd would keep
  // its own page number across a directory swap and resurrect it in a later, larger directory.
  const [paging, setPaging] = useState({ current: 1, pageSize: 10 });

  const directory = listing?.path ?? '/';

  // Clicking through directories fires reads that can land out of order; only the last one may write.
  const seqRef = useRef(0);

  const load = useCallback(
    async (path: string) => {
      const seq = ++seqRef.current;
      setLoading(true);
      setSelected([]);
      const answer = await listAssetFiles(asset.id, path);
      if (seq !== seqRef.current) {
        return;
      }
      if (isFailure(answer)) {
        setReadFailures({ listing: answer });
        // A refresh of the directory already on screen keeps its rows; a directory that was never read has
        // nothing to keep, and the panel says so instead of showing another directory's files.
        setListing((current) => (current !== null && current.path === path ? current : null));
        onRead(escalatedFailure([answer]));
      } else {
        setReadFailures({});
        onRead(null);
        setListing(answer);
        // A delete or a refresh can shrink the directory under the page the operator stands on; clamp so
        // the stored page never points past the end and comes back if the directory grows again.
        setPaging((current) => ({
          pageSize: current.pageSize,
          current: Math.min(
            current.current,
            Math.max(1, Math.ceil(answer.entries.length / current.pageSize)),
          ),
        }));
      }
      setLoading(false);
    },
    [asset.id, onRead],
  );

  const navigate = useCallback(
    (path: string) => {
      setPaging((current) => ({ ...current, current: 1 }));
      void load(path);
    },
    [load],
  );

  useEffect(() => {
    void load('/');
  }, [load]);

  const download = useCallback(
    async (entry: AssetFileEntry) => {
      const path = join(directory, entry.name);
      setBusy(`download:${path}`);
      const answer = await downloadAssetFile(asset.id, path);
      setBusy(null);
      if (isFailure(answer)) {
        onWrite(answer);
        return;
      }
      onWrite(null);
      const url = URL.createObjectURL(answer.blob);
      const anchor = document.createElement('a');
      anchor.href = url;
      anchor.download = answer.filename;
      anchor.click();
      // Revoke on the next tick: revoking synchronously can cancel the download before the browser has
      // taken the object URL, which loses the file on some engines.
      window.setTimeout(() => URL.revokeObjectURL(url), 0);
    },
    [asset.id, directory, onWrite],
  );

  const upload = useCallback(
    async (file: File) => {
      const path = join(directory, file.name);
      setBusy('upload');
      const answer = await uploadAssetFile(asset.id, path, file, replaceExisting);
      setBusy(null);
      if (isFailure(answer)) {
        onWrite(answer);
        return;
      }
      onWrite(null);
      setNotice(t('assets.files.uploadDone', { path: answer.path, size: answer.size }));
      void load(directory);
    },
    [asset.id, directory, load, onWrite, replaceExisting],
  );

  const remove = useCallback(
    async (entry: AssetFileEntry) => {
      setBusy(`delete:${entry.name}`);
      const answer = await deleteAssetEntry(
        asset.id,
        join(directory, entry.name),
        entry.type === 'DIR',
      );
      setBusy(null);
      if (answer !== true) {
        onWrite(answer);
        return;
      }
      onWrite(null);
      setNotice(t('assets.files.deleted', { name: entry.name }));
      void load(directory);
    },
    [asset.id, directory, load, onWrite],
  );

  const openText = useCallback(
    (entry: AssetFileEntry) => {
      const path = join(directory, entry.name);
      setBusy(`text:${path}`);
      setTextPath(path);
    },
    [directory],
  );

  const onLoaded = useCallback(() => setBusy(null), []);
  const onSaved = useCallback(
    (path: string) => {
      setNotice(t('assets.files.saved', { path }));
      void load(directory);
    },
    [directory, load],
  );
  const onCreated = useCallback(
    (name: string) => {
      setNotice(t('assets.files.dirCreated', { name }));
      setNewDirOpen(false);
      void load(directory);
    },
    [directory, load],
  );
  const onRenamed = useCallback(
    (from: string, to: string) => {
      setNotice(t('assets.files.renamed', { from, to }));
      setRenaming(null);
      void load(directory);
    },
    [directory, load],
  );
  const onChmodDone = useCallback(
    (name: string, mode: string) => {
      setNotice(t('assets.files.chmodDone', { name, mode }));
      setChmodTarget(null);
      void load(directory);
    },
    [directory, load],
  );
  const onExtracted = useCallback(
    (report: AssetExtractReport) => {
      setNotice(t('assets.files.extractDone', { files: report.files, bytes: report.bytes }));
      setExtractTarget(null);
      void load(directory);
    },
    [directory, load],
  );
  const onCompressed = useCallback(
    (written: AssetWritten) => {
      setNotice(t('assets.files.compressDone', { path: written.path, size: written.size }));
      setCompressOpen(false);
      setSelected([]);
      void load(directory);
    },
    [directory, load],
  );
  const selectedEntries = (listing?.entries ?? []).filter((entry) => selected.includes(entry.name));

  return {
    canWrite,
    listing,
    readFailures,
    loading,
    notice,
    setNotice,
    busy,
    replaceExisting,
    setReplaceExisting,
    textPath,
    setTextPath,
    newDirOpen,
    setNewDirOpen,
    renaming,
    setRenaming,
    chmodTarget,
    setChmodTarget,
    selected,
    setSelected,
    extractTarget,
    setExtractTarget,
    compressOpen,
    setCompressOpen,
    paging,
    setPaging,
    directory,
    load,
    navigate,
    download,
    upload,
    remove,
    openText,
    onLoaded,
    onSaved,
    onCreated,
    onRenamed,
    onChmodDone,
    onExtracted,
    onCompressed,
    selectedEntries,
  };
}

export type AssetFilesModel = ReturnType<typeof useAssetFiles>;
