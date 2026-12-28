// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  cancelBuildRelease,
  DEFAULT_PAGE_SIZE,
  isFailure,
  startBuildRelease,
  type BuildReleaseTargetView,
  type BuildReleaseView,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { t } from '../../i18n/i18n';
import type { ReleasePrefill, ReleaseRun } from './ReleaseModal';
import { copyRequest, loadReleaseHistory, prefillOf } from './releasePanelModel';
import { useReleasePanelReads } from './useReleasePanelReads';

export type ReleaseFormRequest = { run: ReleaseRun; initial?: ReleasePrefill | undefined };

/**
 * The release tab's reads, writes and modal state. Kept out of the component so the view only composes
 * the history table and the dialogs over one model.
 */
export function useReleasePanel(configId: string, autoOpenBatchId?: string | null) {
  const onWriteFailure = useReport('build-release');
  const historyReport = useReport('build-release-history');
  const [history, setHistory] = useState<BuildReleaseView[] | null>(null);
  // Bumped when a write changes the history, so the picker's wider read is not repeated on every poll.
  const [historyEpoch, setHistoryEpoch] = useState(0);
  const [paging, setPaging] = useState({ pageNo: 1, pageSize: DEFAULT_PAGE_SIZE });
  const [busy, setBusy] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [steps, setSteps] = useState<{
    id: string | null;
    snapshot: BuildReleaseView | null;
  }>({ id: null, snapshot: null });
  const [dialogs, setDialogs] = useState<{
    rollbackFor: BuildReleaseView | null;
    formFor: ReleaseFormRequest | null;
    pickerOpen: boolean;
  }>({ rollbackFor: null, formFor: null, pickerOpen: false });
  const { pageNo, pageSize } = paging;
  const {
    readFailures,
    noteHistoryFailure,
    batchPage,
    batches,
    runs,
    agents,
    loading,
    reloadFull,
    pollBatch,
  } = useReleasePanelReads(configId, pageNo, pageSize);

  const openSteps = useCallback((batch: BuildReleaseView) => {
    setSteps({ id: batch.id, snapshot: batch });
  }, []);
  const closeSteps = useCallback(() => {
    setSteps({ id: null, snapshot: null });
  }, []);
  const setRollbackFor = useCallback((value: BuildReleaseView | null) => {
    setDialogs((current) => ({ ...current, rollbackFor: value }));
  }, []);
  const setFormFor = useCallback((value: ReleaseFormRequest | null) => {
    setDialogs((current) => ({ ...current, formFor: value }));
  }, []);
  const setPickerOpen = useCallback((value: boolean) => {
    setDialogs((current) => ({ ...current, pickerOpen: value }));
  }, []);

  useEffect(() => {
    if (autoOpenBatchId == null) {
      return;
    }
    const batch =
      batches?.find((candidate) => candidate.id === autoOpenBatchId) ??
      history?.find((candidate) => candidate.id === autoOpenBatchId);
    if (batch != null) {
      openSteps(batch);
    }
  }, [batches, history, autoOpenBatchId, openSteps]);

  // The rollback picker needs the whole history, not the page on screen. Reading it inside `reload` made
  // every poll of a running batch fire up to 21 serial requests; this runs on configuration or epoch
  // change instead. A refused page is reported and keeps the previous history - it never silently
  // narrows the picker to a truncated list.
  useEffect(() => {
    let alive = true;
    void loadReleaseHistory(configId).then((result) => {
      if (!alive) {
        return;
      }
      if (result.failure !== undefined) {
        noteHistoryFailure(result.failure);
        historyReport(escalatedFailure([result.failure]));
        return;
      }
      if (result.rows === null) {
        return;
      }
      setHistory(result.rows);
      noteHistoryFailure(null);
      historyReport(null);
    });
    return () => {
      alive = false;
    };
  }, [historyEpoch, configId, historyReport, noteHistoryFailure]);

  const { refresh, lastReadAt, stale } = useLiveRefresh(reloadFull, {
    subject: `${configId}:${pageNo}:${pageSize}`,
    active: batches?.some((batch) => batch.status === 'RUNNING') === true,
    pollRead: pollBatch,
  });

  // Both lookups run once per rendered cell for every batch, and this table polls while a release is in
  // flight. A Map built once per read turns those repeated O(n) scans into O(1) reads.
  const agentNames = useMemo(
    () => new Map(agents.map((agent) => [agent.id, agent.name])),
    [agents],
  );
  const buildNos = useMemo(() => new Map(runs.map((run) => [run.id, run.buildNo])), [runs]);

  const agentName = useCallback((id: string) => agentNames.get(id) ?? id, [agentNames]);

  const buildNoOf = useCallback(
    (runId: string): number | undefined => buildNos.get(runId),
    [buildNos],
  );

  const prefill = useCallback(
    (batch: BuildReleaseView, noticeText: string): ReleasePrefill => prefillOf(batch, noticeText),
    [],
  );

  const submit = useCallback(
    async (batch: BuildReleaseView, targets: BuildReleaseTargetView[]) => {
      if (targets.length === 0) {
        return;
      }
      const request = copyRequest(batch, targets);
      setBusy(batch.id);
      const answer = await startBuildRelease(configId, batch.runId, request);
      setBusy(null);
      if (isFailure(answer)) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      setNotice(t('builds.history.submitted'));
      setHistoryEpoch((value) => value + 1);
      await refresh();
    },
    [onWriteFailure, configId, refresh],
  );

  const stop = useCallback(
    async (batch: BuildReleaseView) => {
      setBusy(batch.id);
      const answer = await cancelBuildRelease(batch.id);
      setBusy(null);
      if (isFailure(answer)) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      setNotice(t('builds.history.cancelled'));
      setHistoryEpoch((value) => value + 1);
      await refresh();
    },
    [onWriteFailure, refresh],
  );

  /** The newest successful batch older than the one the operator is looking at. */
  const previousSuccess = useCallback(
    (batch: BuildReleaseView): BuildReleaseView | null =>
      (history ?? []).find(
        (candidate) =>
          candidate.status === 'SUCCEEDED' &&
          candidate.id !== batch.id &&
          candidate.requestedAtEpochMillis < batch.requestedAtEpochMillis,
      ) ?? null,
    [history],
  );

  const releasable = runs.filter((run) => run.status === 'SUCCEEDED');
  const stepsFor =
    steps.id === null
      ? null
      : (batches?.find((batch) => batch.id === steps.id) ??
        history?.find((batch) => batch.id === steps.id) ??
        steps.snapshot);

  const retryReads = useCallback(() => {
    setHistoryEpoch((value) => value + 1);
    void refresh();
  }, [refresh]);

  return {
    batchPage,
    batches,
    readFailures,
    notice,
    setNotice,
    loading,
    busy,
    refresh,
    lastReadAt,
    stale,
    agentName,
    buildNoOf,
    openSteps,
    closeSteps,
    submit,
    stop,
    previousSuccess,
    prefill,
    rollbackFor: dialogs.rollbackFor,
    setRollbackFor,
    formFor: dialogs.formFor,
    setFormFor,
    stepsFor,
    pickerOpen: dialogs.pickerOpen,
    setPickerOpen,
    releasable,
    retryReads,
    setPage: (current: number, size: number) => {
      setPaging({ pageNo: current, pageSize: size });
    },
  };
}

export type ReleasePanelModel = ReturnType<typeof useReleasePanel>;
