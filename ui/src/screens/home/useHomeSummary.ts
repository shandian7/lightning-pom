// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useState } from 'react';
import {
  isFailure,
  listAgentLabels,
  readAlertSummary,
  readAuditHealth,
  readAuditTail,
  readOpsSummary,
  readUsage,
  type AgentLabel,
  type AlertSummary,
  type AuditEntry,
  type AuditHealth,
  type Failure,
  type OpsSummary,
  type UsageView,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import type { HomeData, HomeRead, HomeReadFailures } from './types';

/**
 * Owns the six aggregate reads and their refresh lifecycle. Presentation components receive plain data and
 * do not fetch, poll or report failures themselves.
 */
export function useHomeSummary(windowDays: number) {
  const onFailure = useReport('home');
  const onLiveFailure = useReport('home-live');

  const [summary, setSummary] = useState<OpsSummary | null>(null);
  const [usage, setUsage] = useState<UsageView | null>(null);
  const [labels, setLabels] = useState<AgentLabel[] | null>(null);
  const [alertSummary, setAlertSummary] = useState<AlertSummary | null>(null);
  const [entries, setEntries] = useState<AuditEntry[] | null>(null);
  const [chain, setChain] = useState<AuditHealth | null>(null);
  const [readFailures, setReadFailures] = useState<HomeReadFailures>({});
  const [loading, setLoading] = useState(true);

  const reloadFull = useCallback(async () => {
    setLoading(true);
    const [summaryAnswer, usageAnswer, labelsAnswer, alertAnswer, tailAnswer, chainAnswer] =
      await Promise.all([
        readOpsSummary(15),
        readUsage(windowDays),
        listAgentLabels(),
        readAlertSummary(),
        readAuditTail(null, 12),
        readAuditHealth(),
      ]);
    const failures: Partial<Record<HomeRead, Failure>> = {};
    if (isFailure(summaryAnswer)) {
      failures.summary = summaryAnswer;
    } else {
      setSummary(summaryAnswer);
    }
    if (isFailure(usageAnswer)) {
      failures.usage = usageAnswer;
    } else {
      setUsage(usageAnswer);
    }
    if (isFailure(labelsAnswer)) {
      failures.labels = labelsAnswer;
    } else {
      setLabels(labelsAnswer);
    }
    if (isFailure(alertAnswer)) {
      failures.alertSummary = alertAnswer;
    } else {
      setAlertSummary(alertAnswer);
    }
    if (isFailure(tailAnswer)) {
      failures.entries = tailAnswer;
    } else {
      setEntries(tailAnswer.entries);
    }
    if (isFailure(chainAnswer)) {
      failures.chain = chainAnswer;
    } else {
      setChain(chainAnswer);
    }
    setReadFailures(failures);
    onFailure(escalatedFailure(Object.values(failures)));
    setLoading(false);
    return Object.keys(failures).length === 0;
  }, [onFailure, windowDays]);

  const pollActive = useCallback(async () => {
    const [summaryAnswer, alertAnswer] = await Promise.all([
      readOpsSummary(15),
      readAlertSummary(),
    ]);
    // A failed poll keeps the previous answer on screen: the numbers are older, not gone, and the failure
    // slot below says which one. Replacing them with dashes would make a transient read look like a fleet
    // that emptied.
    if (!isFailure(summaryAnswer)) {
      setSummary(summaryAnswer);
    }
    if (!isFailure(alertAnswer)) {
      setAlertSummary(alertAnswer);
    }
    const polled: Failure[] = [];
    if (isFailure(summaryAnswer)) {
      polled.push(summaryAnswer);
    }
    if (isFailure(alertAnswer)) {
      polled.push(alertAnswer);
    }
    onLiveFailure(escalatedFailure(polled));
    setReadFailures((current) => {
      const next = { ...current };
      if (isFailure(summaryAnswer)) {
        next.summary = summaryAnswer;
      } else {
        delete next.summary;
      }
      if (isFailure(alertAnswer)) {
        next.alertSummary = alertAnswer;
      } else {
        delete next.alertSummary;
      }
      return next;
    });
    return !isFailure(summaryAnswer) && !isFailure(alertAnswer);
  }, [onLiveFailure]);

  const { refresh, lastReadAt, stale } = useLiveRefresh(reloadFull, {
    // Only a tenant with work in flight is worth polling; a settled front page is read on focus. The
    // aggregates are the only reads a tick needs: the trend, the labels and the audit tail move on a scale
    // of days, not five seconds.
    subject: String(windowDays),
    active:
      (summary?.inFlightTransfers ?? 0) > 0 || (alertSummary?.deliveries.byStatus.PENDING ?? 0) > 0,
    pollRead: pollActive,
  });

  const data: HomeData = {
    summary,
    usage,
    labels,
    alertSummary,
    entries,
    chain,
    readFailures,
    loading,
  };

  return { data, refresh, lastReadAt, stale };
}
