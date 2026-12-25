// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  isFailure,
  listAgentLabels,
  listAgents,
  type Agent,
  type AgentLabel,
  type Failure,
  type Page,
} from '../../api/api';
import { escalatedFailure } from '../../components/failurePolicy';
import { useReport } from '../../components/FailureReporter';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { usePagedRead } from '../../hooks/usePagedRead';
import { agentStatusOf, matchesAgentStatus } from './agentStatus';

/** The agents roster's reads, label filter, selection and route-derived status filter. */
export function useAgentsScreen(
  segments: string[],
  navigate: (path: string, replace?: boolean) => void,
) {
  const onReadFailure = useReport('agents');
  const [selectedIds, setSelectedIds] = useState<string[]>([]);
  const [batchOpen, setBatchOpen] = useState(false);
  const [enrollOpen, setEnrollOpen] = useState(false);
  const [labels, setLabels] = useState<AgentLabel[]>([]);
  const [labelFilter, setLabelFilter] = useState<string | undefined>();

  // The roster and the labels are two reads with two answers: a refused one stays beside the table it
  // belongs to, while a session-level refusal (401, unreachable, password change) still travels to the
  // shell. Successful data is kept - one refused read never blanks the other.
  const [readFailures, setReadFailures] = useState<{ roster?: Failure; labels?: Failure }>({});
  const readFailuresRef = useRef<{ roster?: Failure; labels?: Failure }>({});
  const noteReadFailure = useCallback(
    (key: 'roster' | 'labels', failure: Failure | null) => {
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

  // A fresh read can retire rows the operator still has selected; the selection is re-synced after
  // the page settles, rather than letting stale ids ride into the batch drawer.
  const syncSelection = useCallback((answer: Page<Agent>) => {
    setSelectedIds((current) => current.filter((id) => answer.records.some((a) => a.id === id)));
  }, []);

  const {
    page: agents,
    pageNo,
    setPageNo,
    pageSize,
    setPageSize,
    loading,
    reload,
  } = usePagedRead<Agent>({
    fetch: listAgents,
    onFailure: (failure) => noteReadFailure('roster', failure),
    onLoaded: syncSelection,
  });

  const labelsLoaded = useRef(false);
  const loadLabels = useCallback(async () => {
    if (labelsLoaded.current) {
      return;
    }
    labelsLoaded.current = true;
    const answer = await listAgentLabels();
    if (isFailure(answer)) {
      labelsLoaded.current = false;
      noteReadFailure('labels', answer);
      return;
    }
    noteReadFailure('labels', null);
    setLabels(answer);
  }, [noteReadFailure]);

  // The fleet chart reads the same labels as the filter, so they are loaded with the screen rather than
  // only when an operator opens the filter.
  useEffect(() => {
    void loadLabels();
  }, [loadLabels]);

  const clearFilters = () => {
    setLabelFilter(undefined);
    navigate('', true);
  };

  const labelOptions = useMemo(
    () => Array.from(new Set(labels.map((label) => `${label.key}=${label.value}`))).sort(),
    [labels],
  );
  // The deep links from the front page are filter segments rather than a hidden widget state:
  // `#/agents/filter/stale` survives a reload, a copied URL and browser Back without this screen
  // having to own another piece of route state.
  const statusFilter = segments[1] === 'filter' ? agentStatusOf(segments[2]) : null;
  const visibleAgents = useMemo(
    () =>
      (agents?.records ?? []).filter(
        (agent) =>
          (statusFilter === null || matchesAgentStatus(agent, statusFilter, Date.now())) &&
          (labelFilter === undefined ||
            labels.some(
              (label) =>
                label.agentId === agent.id && `${label.key}=${label.value}` === labelFilter,
            )),
      ),
    [agents, labels, labelFilter, statusFilter],
  );

  const { refresh, lastReadAt, stale } = useLiveRefresh(reload, {
    subject: `${pageNo}:${pageSize}`,
  });

  const filtered = statusFilter !== null || labelFilter !== undefined;

  return {
    selectedIds,
    setSelectedIds,
    batchOpen,
    setBatchOpen,
    enrollOpen,
    setEnrollOpen,
    labels,
    labelFilter,
    setLabelFilter,
    readFailures,
    agents,
    pageNo,
    setPageNo,
    pageSize,
    setPageSize,
    loading,
    refresh,
    lastReadAt,
    stale,
    labelOptions,
    statusFilter,
    visibleAgents,
    loadLabels,
    filtered,
    clearFilters,
  };
}

export type AgentsScreenModel = ReturnType<typeof useAgentsScreen>;
