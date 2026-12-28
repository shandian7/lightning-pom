// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useRef, useState } from 'react';
import {
  isFailure,
  listAgents,
  listBuildRuns,
  listConfigBuildReleases,
  type Agent,
  type BuildReleaseView,
  type BuildRunSummary,
  type Failure,
  type Page,
} from '../../api/api';
import { escalatedFailure } from '../../components/failurePolicy';
import { useReport } from '../../components/FailureReporter';
import { withoutFailure } from '../../utils/failureMap';

export type ReleaseReadFailures = {
  batch?: Failure;
  runs?: Failure;
  agents?: Failure;
  history?: Failure;
};

/**
 * The release panel's paged batch read, the run/agent lookups and their failure slots. Polling the
 * batch page is part of this read because a poll is the same request with the same failure slot.
 */
export function useReleasePanelReads(configId: string, pageNo: number, pageSize: number) {
  const onHistoryFailure = useReport('build-release-history');
  const [readFailures, setReadFailures] = useState<ReleaseReadFailures>({});
  const [batchPage, setBatchPage] = useState<Page<BuildReleaseView> | null>(null);
  const [catalog, setCatalog] = useState<{ runs: BuildRunSummary[]; agents: Agent[] }>({
    runs: [],
    agents: [],
  });
  const [loading, setLoading] = useState(true);
  const runsRef = useRef(new Set<string>());

  const applyRuns = useCallback((rows: BuildRunSummary[]) => {
    setCatalog((current) => ({ ...current, runs: rows }));
    runsRef.current = new Set(rows.map((run) => run.id));
  }, []);

  const applyAgents = useCallback((rows: Agent[]) => {
    setCatalog((current) => ({ ...current, agents: rows }));
  }, []);

  const noteHistoryFailure = useCallback((failure: Failure | null) => {
    setReadFailures((current) =>
      failure === null ? withoutFailure(current, 'history') : { ...current, history: failure },
    );
  }, []);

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
      applyAgents(agentAnswer.records);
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
  }, [applyAgents, applyRuns, onHistoryFailure, configId, pageNo, pageSize]);

  const pollBatch = useCallback(async (): Promise<boolean> => {
    const answer = await listConfigBuildReleases(configId, pageNo, pageSize);
    if (isFailure(answer)) {
      setReadFailures((current) => ({ ...current, batch: answer }));
      onHistoryFailure(escalatedFailure([answer]));
      return false;
    }
    setBatchPage(answer);
    setReadFailures((current) => withoutFailure(current, 'batch'));
    const hasNewRun = answer.records.some((batch) => !runsRef.current.has(batch.runId));
    if (hasNewRun) {
      const runsAnswer = await listBuildRuns(configId, 1, 200);
      if (isFailure(runsAnswer)) {
        setReadFailures((current) => ({ ...current, runs: runsAnswer }));
        onHistoryFailure(escalatedFailure([runsAnswer]));
        return false;
      }
      applyRuns(runsAnswer.records);
      setReadFailures((current) => withoutFailure(current, 'runs'));
    }
    onHistoryFailure(null);
    return true;
  }, [applyRuns, onHistoryFailure, pageNo, pageSize, configId]);

  return {
    readFailures,
    noteHistoryFailure,
    batchPage,
    batches: batchPage?.records ?? null,
    runs: catalog.runs,
    agents: catalog.agents,
    loading,
    reloadFull,
    pollBatch,
  };
}
