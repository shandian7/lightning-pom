// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useRef, useState } from 'react';
import {
  browseAgentFiles,
  isFailure,
  listAgentFileRoots,
  pullFile,
  readAgentFileText,
  type Agent,
  type AgentFileText,
  type Failure,
  type FileEntry,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';

/** The read-only file browser's roots, directory listing, preview and download state. */
export function useFileBrowser(agent: Agent) {
  const onReadFailure = useReport('agent-files');
  // A download is a one-off fetch with a browser side effect, not panel data: its refusal stays a shell
  // alert rather than an inline stack that could not meaningfully retry it.
  const onDownloadFailure = useReport('agent-files-download');
  const [readFailures, setReadFailures] = useState<{ listing?: Failure; preview?: Failure }>({});
  const readFailuresRef = useRef<{ listing?: Failure; preview?: Failure }>({});
  const noteReadFailure = useCallback(
    (key: 'listing' | 'preview', failure: Failure | null) => {
      const next = { ...readFailuresRef.current };
      if (failure === null) {
        delete next[key];
      } else {
        next[key] = failure;
      }
      readFailuresRef.current = next;
      setReadFailures(next);
      onReadFailure(escalatedFailure(Object.values(next)));
    },
    [onReadFailure],
  );
  const [roots, setRoots] = useState<FileEntry[]>([]);
  const [rootId, setRootId] = useState<string | null>(null);
  const [path, setPath] = useState('');
  const [entries, setEntries] = useState<FileEntry[]>([]);
  // The directory was longer than the protocol's window, so what is on screen is not all of it.
  const [truncated, setTruncated] = useState(false);
  const [loading, setLoading] = useState(false);
  const [preview, setPreview] = useState<{ file: FileEntry; view: AgentFileText } | null>(null);
  // A click on a file waits for a read and a click on download waits for a pull; both used to look like
  // nothing happened, and the download button could be pressed again while the first one was in flight.
  const [openingPath, setOpeningPath] = useState<string | null>(null);
  const [downloadingPath, setDownloadingPath] = useState<string | null>(null);
  // The file whose text read failed, so the inline retry re-asks that same file.
  const previewTarget = useRef<FileEntry | null>(null);
  // Controlled paging: the browser reads a whole directory, so a page number must belong to the directory
  // it was chosen in. antd's own state would keep it and clamp it into the next directory instead.
  const [paging, setPaging] = useState({ current: 1, pageSize: 10 });
  // The root and path actually on screen; compared before a read so only a real move resets the page.
  const shownRef = useRef<{ root: string | null; path: string }>({ root: null, path: '' });

  const loadRoots = useCallback(async () => {
    const answer = await listAgentFileRoots(agent.id);
    if (isFailure(answer)) {
      noteReadFailure('listing', answer);
      return;
    }
    noteReadFailure('listing', null);
    setRoots(answer);
    setRootId((current) => current ?? answer[0]?.name ?? null);
  }, [noteReadFailure, agent.id]);

  const loadPath = useCallback(
    async (root: string, nextPath: string) => {
      const shown = shownRef.current;
      // A refresh re-reads the directory on screen and keeps the page; a move starts at the first page.
      const moved = shown.root !== root || shown.path !== nextPath;
      setLoading(true);
      const answer = await browseAgentFiles(agent.id, root, nextPath);
      setLoading(false);
      if (isFailure(answer)) {
        noteReadFailure('listing', answer);
        return;
      }
      noteReadFailure('listing', null);
      shownRef.current = { root, path: nextPath };
      setPath(nextPath);
      setEntries(answer.entries);
      setTruncated(answer.truncated);
      setPaging((current) => ({
        pageSize: current.pageSize,
        current: moved
          ? 1
          : Math.min(
              current.current,
              Math.max(1, Math.ceil(answer.entries.length / current.pageSize)),
            ),
      }));
    },
    [noteReadFailure, agent.id],
  );

  useEffect(() => {
    void loadRoots();
  }, [loadRoots]);

  useEffect(() => {
    if (rootId !== null) {
      void loadPath(rootId, '');
    }
  }, [loadPath, rootId]);

  const openText = useCallback(
    async (entry: FileEntry) => {
      if (rootId === null) {
        return;
      }
      previewTarget.current = entry;
      setOpeningPath(entry.path);
      const answer = await readAgentFileText(agent.id, rootId, entry.path);
      setOpeningPath(null);
      if (isFailure(answer)) {
        noteReadFailure('preview', answer);
        return;
      }
      noteReadFailure('preview', null);
      setPreview({ file: entry, view: answer });
    },
    [noteReadFailure, agent.id, rootId],
  );

  const open = useCallback(
    async (entry: FileEntry) => {
      if (rootId === null) {
        return;
      }
      if (entry.directory) {
        void loadPath(rootId, entry.path);
        return;
      }
      await openText(entry);
    },
    [rootId, loadPath, openText],
  );

  const download = useCallback(
    async (entry: FileEntry) => {
      if (rootId === null) {
        return;
      }
      setDownloadingPath(entry.path);
      const answer = await pullFile(agent.id, rootId, entry.path);
      setDownloadingPath(null);
      if (isFailure(answer)) {
        onDownloadFailure(answer);
        return;
      }
      onDownloadFailure(null);
      const url = URL.createObjectURL(answer.blob);
      const link = document.createElement('a');
      link.href = url;
      link.download = answer.filename;
      link.click();
      // Revoke on the next tick: revoking synchronously can cancel the download before the browser has
      // taken the object URL, which loses the file on some engines.
      window.setTimeout(() => URL.revokeObjectURL(url), 0);
    },
    [rootId, agent.id, onDownloadFailure],
  );

  const segments = path === '' ? [] : path.split('/');

  return {
    readFailures,
    roots,
    rootId,
    setRootId,
    path,
    entries,
    truncated,
    loading,
    preview,
    setPreview,
    openingPath,
    downloadingPath,
    previewTarget,
    paging,
    setPaging,
    loadRoots,
    loadPath,
    openText,
    open,
    download,
    segments,
  };
}

export type FileBrowserModel = ReturnType<typeof useFileBrowser>;
