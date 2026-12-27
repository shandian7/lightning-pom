// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  cancelBuildRelease,
  DEFAULT_PAGE_SIZE,
  isFailure,
  listAgents,
  listBuildRuns,
  listConfigBuildReleases,
  startBuildRelease,
  type Agent,
  type BuildReleaseTargetView,
  type BuildReleaseView,
  type BuildReleaseWrite,
  type BuildRunSummary,
  type Failure,
  type Page,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { t } from '../../i18n/i18n';
import type { ReleasePrefill, ReleaseRun } from './ReleaseModal';

export type ReleaseFormRequest = { run: ReleaseRun; initial?: ReleasePrefill | undefined };

/**
 * The release tab's reads, writes and modal state. Kept out of the component so the view only composes
 * the history table and the dialogs over one model.
 */
export function useReleasePanel(configId: string, autoOpenBatchId?: string | null) {
  const onHistoryFailure = useReport('build-release-history');
  const onWriteFailure = useReport('build-release');
  const [readFailures, setReadFailures] = useState<{
    batch?: Failure;
    runs?: Failure;
    agents?: Failure;
    history?: Failure;
  }>({});
  const [batchPage, setBatchPage] = useState<Page<BuildReleaseView> | null>(null);
  const batches = batchPage?.records ?? null;
  // The rollback door looks for the newest earlier success anywhere in the configuration's history, not
  // just on the page being viewed - that batch may belong to a run that has left the recent window.
  const [history, setHistory] = useState<BuildReleaseView[] | null>(null);
  // Bumped when a write changes the history, so the picker's wider read is not repeated on every poll.
  const [historyEpoch, setHistoryEpoch] = useState(0);
  const [runs, setRuns] = useState<BuildRunSummary[]>([]);
  const [agents, setAgents] = useState<Agent[]>([]);
  const [pageNo, setPageNo] = useState(1);
  const [pageSize, setPageSize] = useState(DEFAULT_PAGE_SIZE);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [stepsForId, setStepsForId] = useState<string | null>(null);
  const [stepsSnapshot, setStepsSnapshot] = useState<BuildReleaseView | null>(null);
  const [rollbackFor, setRollbackFor] = useState<BuildReleaseView | null>(null);
  const [formFor, setFormFor] = useState<ReleaseFormRequest | null>(null);
  const [pickerOpen, setPickerOpen] = useState(false);
  const runsRef = useRef(new Set<string>());

  const openSteps = useCallback((batch: BuildReleaseView) => {
    setStepsForId(batch.id);
    setStepsSnapshot(batch);
  }, []);
  const closeSteps = useCallback(() => {
    setStepsForId(null);
    setStepsSnapshot(null);
  }, []);
  const applyRuns = useCallback((rows: BuildRunSummary[]) => {
    setRuns(rows);
    runsRef.current = new Set(rows.map((run) => run.id));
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

  const reloadFull = useCallback(async (): Promise<boolean> => {
    setLoading(true);
    const [batchAnswer, runsAnswer, agentAnswer] = await Promise.all([
      listConfigBuildReleases(configId, pageNo, pageSize),
      listBuildRuns(configId, 1, 200),
      listAgents(),
    ]);
    const failures: { batch?: Failure; runs?: Failure; agents?: Failure } = {};
    if (isFailure(batchAnswer)) {
      failures.batch = batchAnswer;
    } else {
      setBatchPage(batchAnswer);
    }
    if (isFailure(runsAnswer)) {
      failures.runs = runsAnswer;
    } else {
      applyRuns(runsAnswer.records);
    }
    if (isFailure(agentAnswer)) {
      failures.agents = agentAnswer;
    } else {
      setAgents(agentAnswer.records);
    }
    setReadFailures((current) => {
      const next = { ...current };
      for (const key of ['batch', 'runs', 'agents'] as const) {
        if (failures[key] === undefined) {
          delete next[key];
        } else {
          next[key] = failures[key];
        }
      }
      return next;
    });
    onHistoryFailure(escalatedFailure(Object.values(failures)));
    setLoading(false);
    return Object.keys(failures).length === 0;
  }, [applyRuns, onHistoryFailure, configId, pageNo, pageSize]);

  const pollBatch = useCallback(async (): Promise<boolean> => {
    const answer = await listConfigBuildReleases(configId, pageNo, pageSize);
    if (isFailure(answer)) {
      setReadFailures((current) => ({ ...current, batch: answer }));
      onHistoryFailure(escalatedFailure([answer]));
      return false;
    }
    setBatchPage(answer);
    setReadFailures((current) => {
      if (current.batch === undefined) {
        return current;
      }
      const next = { ...current };
      delete next.batch;
      return next;
    });
    const hasNewRun = answer.records.some((batch) => !runsRef.current.has(batch.runId));
    if (hasNewRun) {
      const runsAnswer = await listBuildRuns(configId, 1, 200);
      if (isFailure(runsAnswer)) {
        setReadFailures((current) => ({ ...current, runs: runsAnswer }));
        onHistoryFailure(escalatedFailure([runsAnswer]));
        return false;
      }
      applyRuns(runsAnswer.records);
      setReadFailures((current) => {
        if (current.runs === undefined) {
          return current;
        }
        const next = { ...current };
        delete next.runs;
        return next;
      });
    }
    onHistoryFailure(null);
    return true;
  }, [applyRuns, onHistoryFailure, pageNo, pageSize, configId]);

  // The rollback picker needs the whole history, not the page on screen. Reading it inside `reload` made
  // every poll of a running batch fire up to 21 serial requests; this runs on configuration or epoch
  // change instead. A refused page is reported and keeps the previous history - it never silently
  // narrows the picker to a truncated list.
  useEffect(() => {
    let alive = true;
    const load = async (): Promise<void> => {
      const first = await listConfigBuildReleases(configId, 1, 200);
      if (!alive) {
        return;
      }
      if (isFailure(first)) {
        setReadFailures((current) => ({ ...current, history: first }));
        onHistoryFailure(escalatedFailure([first]));
        return;
      }
      let all = first.records;
      const pages = Math.min(first.pages, 20);
      const results: Awaited<ReturnType<typeof listConfigBuildReleases>>[] = [];
      results[1] = first;
      let nextPage = 2;
      const workers = Array.from({ length: Math.min(3, Math.max(0, pages - 1)) }, async () => {
        while (nextPage <= pages) {
          const current = nextPage;
          nextPage += 1;
          results[current] = await listConfigBuildReleases(configId, current, 200);
        }
      });
      await Promise.all(workers);
      if (!alive) {
        return;
      }
      for (let current = 2; current <= pages; current += 1) {
        const next = results[current];
        if (!next || isFailure(next)) {
          if (next) {
            const failure = next;
            setReadFailures((current) => ({ ...current, history: failure }));
            onHistoryFailure(escalatedFailure([failure]));
          }
          return;
        }
        all = all.concat(next.records);
      }
      if (!alive) {
        return;
      }
      setHistory(all);
      setReadFailures((current) => {
        if (current.history === undefined) {
          return current;
        }
        const next = { ...current };
        delete next.history;
        return next;
      });
      onHistoryFailure(null);
    };
    void load();
    return () => {
      alive = false;
    };
  }, [historyEpoch, onHistoryFailure, configId]);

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
    (batch: BuildReleaseView, noticeText: string): ReleasePrefill => ({
      targets: batch.targets.map((target) => ({
        targetAgentId: target.agentId,
        rootId: target.rootId,
        path: target.targetPath,
        replaceExisting: target.replaceExisting,
      })),
      preScriptId: batch.preScriptId,
      postScriptId: batch.postScriptId,
      notice: noticeText,
    }),
    [],
  );

  const submit = useCallback(
    async (batch: BuildReleaseView, targets: BuildReleaseTargetView[]) => {
      if (targets.length === 0) {
        return;
      }
      const request: BuildReleaseWrite = {
        targets: targets.map((target) => ({
          targetAgentId: target.agentId,
          rootId: target.rootId,
          path: target.targetPath,
          replaceExisting: target.replaceExisting,
        })),
        ...(batch.preScriptId == null ? {} : { preScriptId: batch.preScriptId }),
        ...(batch.postScriptId == null ? {} : { postScriptId: batch.postScriptId }),
      };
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
    stepsForId === null
      ? null
      : (batches?.find((batch) => batch.id === stepsForId) ??
        history?.find((batch) => batch.id === stepsForId) ??
        stepsSnapshot);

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
    rollbackFor,
    setRollbackFor,
    formFor,
    setFormFor,
    stepsFor,
    pickerOpen,
    setPickerOpen,
    releasable,
    retryReads,
    setPage: (current: number, size: number) => {
      setPageNo(current);
      setPageSize(size);
    },
  };
}

export type ReleasePanelModel = ReturnType<typeof useReleasePanel>;
