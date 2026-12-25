// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { App as AntApp } from 'antd';
import {
  deleteAlertChannel,
  deleteAlertRule,
  isFailure,
  listAlertChannels,
  listAlertDeliveries,
  listAlertEvents,
  listAlertRules,
  previewAlertRule,
  resendAlertDelivery,
  testAlertChannel,
  type AlertChannelView,
  type AlertDeliveryView,
  type AlertEventView,
  type AlertRuleView,
  type Failure,
} from '../../api/api';
import { escalatedFailure } from '../../components/failurePolicy';
import { useReport } from '../../components/FailureReporter';
import { usePagedRead } from '../../hooks/usePagedRead';
import { t } from '../../i18n/i18n';
import { usePermissions } from '../../permissions/PermissionProvider';
import {
  alertChannelColumns,
  alertDeliveryColumns,
  alertEventColumns,
  alertRuleColumns,
} from './columns';
import type { AlertTabKey } from './AlertsTabs';
import type { RulePreview } from './PreviewModal';

const RULE_FILTER_LIMIT = 200;

function deliveryStatusOf(value: string | undefined): AlertDeliveryView['status'] | null {
  return value === 'PENDING' || value === 'SENT' || value === 'DEAD' ? value : null;
}

/** The alert screen's four paged reads, their failure state, the write actions and the column builders. */
export function useAlertsScreen(
  tab: AlertTabKey,
  segments: string[],
  navigate: (next: string, replace?: boolean) => void,
) {
  const { modal } = AntApp.useApp();
  const onReadFailure = useReport('alerts');
  const onWriteFailure = useReport('alerts-write');
  const permissions = usePermissions();
  const canWriteRules = permissions.can('MANAGE_ALERTS');
  const canWriteChannels = permissions.can('MANAGE_ALERT_CHANNELS');
  const [eventRule, setEventRule] = useState<string | null>(null);
  // Each tab's read keeps its answer next to its own table: rules and channels read with the screen, the transition log and the delivery queue once their tab opens, which is what `enabled` preserves.
  const [readFailures, setReadFailures] = useState<Partial<Record<AlertTabKey, Failure>>>({});
  const readFailuresRef = useRef<Partial<Record<AlertTabKey, Failure>>>({});
  const noteRead = useCallback(
    (key: AlertTabKey, failure: Failure | null) => {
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
  const rulesRead = usePagedRead<AlertRuleView>({
    fetch: listAlertRules,
    onFailure: (failure) => noteRead('rules', failure),
  });
  const channelsRead = usePagedRead<AlertChannelView>({
    fetch: listAlertChannels,
    onFailure: (failure) => noteRead('channels', failure),
  });
  const eventsFetch = useCallback(
    (current: number, size: number) => listAlertEvents(eventRule, current, size),
    [eventRule],
  );
  const eventsRead = usePagedRead<AlertEventView>({
    fetch: eventsFetch,
    onFailure: (failure) => noteRead('events', failure),
    enabled: tab === 'events',
  });
  const deliveriesRead = usePagedRead<AlertDeliveryView>({
    fetch: listAlertDeliveries,
    onFailure: (failure) => noteRead('deliveries', failure),
    enabled: tab === 'deliveries',
  });
  const rules = rulesRead.page;
  // The rule filter used to be built from the rules table's current page, so every rule past the tenth
  // could not be chosen at all. The filter now reads its own, much larger page and says when that is all.
  const [ruleFilter, setRuleFilter] = useState<{
    records: AlertRuleView[];
    total: number;
  } | null>(null);
  useEffect(() => {
    if (tab !== 'events') {
      return;
    }
    let live = true;
    listAlertRules(1, RULE_FILTER_LIMIT).then((answer) => {
      if (!live || isFailure(answer)) {
        return;
      }
      setRuleFilter({ records: answer.records, total: answer.total });
    });
    return () => {
      live = false;
    };
    // Re-read when the rules list itself was reloaded (a create or a delete), so the options follow it.
  }, [tab, rules]);
  const channels = channelsRead.page;
  const events = eventsRead.page;
  const deliveries = deliveriesRead.page;
  // Home's attention links address the queue by status: `#/alerts/deliveries/status/DEAD`.
  // Keeping the filter in the fragment makes the hand-over link reload-stable and Back-correct.
  const deliveryStatus =
    tab === 'deliveries' && segments[2] === 'status' ? deliveryStatusOf(segments[3]) : null;
  const visibleDeliveries = useMemo(
    () =>
      deliveryStatus === null
        ? (deliveries?.records ?? [])
        : (deliveries?.records ?? []).filter((row) => row.status === deliveryStatus),
    [deliveries, deliveryStatus],
  );
  const [busy, setBusy] = useState(false);
  const [editor, setEditor] = useState<{ open: boolean; editing: AlertRuleView | null }>({
    open: false,
    editing: null,
  });
  const [preview, setPreview] = useState<RulePreview | null>(null);
  const [silencing, setSilencing] = useState<AlertRuleView | null>(null);
  const [channelEditor, setChannelEditor] = useState<{
    open: boolean;
    editing: AlertChannelView | null;
  }>({ open: false, editing: null });

  const removeRule = useCallback(
    async (rule: AlertRuleView) => {
      setBusy(true);
      try {
        const answer = await deleteAlertRule(rule.id);
        if (answer !== true) {
          onWriteFailure(answer);
          return;
        }
        onWriteFailure(null);
        void rulesRead.reload();
      } finally {
        setBusy(false);
      }
    },
    [onWriteFailure, rulesRead.reload],
  );

  const removeChannel = useCallback(
    async (channel: AlertChannelView) => {
      setBusy(true);
      try {
        const answer = await deleteAlertChannel(channel.id);
        if (answer !== true) {
          onWriteFailure(answer);
          return;
        }
        onWriteFailure(null);
        void channelsRead.reload();
      } finally {
        setBusy(false);
      }
    },
    [channelsRead.reload, onWriteFailure],
  );

  const testChannel = useCallback(
    async (channel: AlertChannelView) => {
      setBusy(true);
      try {
        const answer = await testAlertChannel(channel.id);
        if (isFailure(answer)) {
          onWriteFailure(answer);
          return;
        }
        onWriteFailure(null);
        modal.info({
          title: t('alerts.testResult'),
          content: answer.sent ? t('alerts.testSent') : answer.detail,
        });
      } finally {
        setBusy(false);
      }
    },
    [onWriteFailure, modal.info],
  );

  const resend = useCallback(
    async (delivery: AlertDeliveryView) => {
      setBusy(true);
      try {
        const answer = await resendAlertDelivery(delivery.id);
        if (isFailure(answer)) {
          onWriteFailure(answer);
          return;
        }
        onWriteFailure(null);
        void deliveriesRead.reload();
      } finally {
        setBusy(false);
      }
    },
    [deliveriesRead.reload, onWriteFailure],
  );

  const runPreview = useCallback(
    async (rule: AlertRuleView) => {
      // A preview is a read, but it opens a modal; sharing the write busy flag keeps two actions from
      // interleaving their failure alerts and modal state.
      if (busy) {
        return;
      }
      setBusy(true);
      try {
        const answer = await previewAlertRule(rule.id);
        if (isFailure(answer)) {
          onWriteFailure(answer);
          return;
        }
        onWriteFailure(null);
        setPreview({
          rule,
          complete: answer.complete,
          candidates: answer.candidates as Record<string, unknown>[],
        });
      } finally {
        setBusy(false);
      }
    },
    [busy, onWriteFailure],
  );

  const ruleColumns = useMemo(
    () =>
      alertRuleColumns({
        canWriteRules,
        busy,
        runPreview: (row) => void runPreview(row),
        editRule: (row) => setEditor({ open: true, editing: row }),
        silenceRule: (row) => setSilencing(row),
        removeRule: (row) => void removeRule(row),
      }),
    [busy, canWriteRules, removeRule, runPreview],
  );

  const channelColumns = useMemo(
    () =>
      alertChannelColumns({
        canWriteChannels,
        busy,
        testChannel: (row) => void testChannel(row),
        editChannel: (row) => setChannelEditor({ open: true, editing: row }),
        removeChannel: (row) => void removeChannel(row),
      }),
    [busy, canWriteChannels, removeChannel, testChannel],
  );

  const eventColumns = useMemo(() => alertEventColumns(), []);

  const deliveryColumns = useMemo(
    () =>
      alertDeliveryColumns({
        canWriteRules,
        busy,
        resend: (row) => void resend(row),
      }),
    [busy, canWriteRules, resend],
  );

  const reloadTab = (key: AlertTabKey) => {
    if (key === 'rules') {
      void rulesRead.reload();
    } else if (key === 'events') {
      void eventsRead.reload();
    } else if (key === 'channels') {
      void channelsRead.reload();
    } else {
      void deliveriesRead.reload();
    }
  };

  return {
    canWriteRules,
    canWriteChannels,
    readFailures,
    rules,
    events,
    channels,
    deliveries,
    eventRule,
    setEventRule,
    ruleFilter,
    visibleDeliveries,
    deliveryStatus,
    busy,
    editor,
    setEditor,
    preview,
    setPreview,
    silencing,
    setSilencing,
    channelEditor,
    setChannelEditor,
    ruleColumns,
    channelColumns,
    eventColumns,
    deliveryColumns,
    rulesRead,
    channelsRead,
    eventsRead,
    deliveriesRead,
    reloadTab,
    onDeliveryStatusChange: (next: AlertDeliveryView['status'] | null) =>
      navigate(next === null ? 'deliveries' : `deliveries/status/${next}`, true),
  };
}

export type AlertsScreenModel = ReturnType<typeof useAlertsScreen>;
