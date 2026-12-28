// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { App as AntApp } from 'antd';
import {
  isFailure,
  listAlertChannels,
  listAlertDeliveries,
  listAlertEvents,
  listAlertRules,
  type AlertChannelView,
  type AlertDeliveryView,
  type AlertEventView,
  type AlertRuleView,
  type Failure,
} from '../../api/api';
import { escalatedFailure } from '../../components/failurePolicy';
import { useReport } from '../../components/FailureReporter';
import { usePagedRead } from '../../hooks/usePagedRead';
import { usePermissions } from '../../permissions/PermissionProvider';
import type { AlertTabKey } from './AlertsTabs';
import { useAlertColumns } from './useAlertColumns';
import { useAlertWrites } from './useAlertWrites';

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
  const [editor, setEditor] = useState<{ open: boolean; editing: AlertRuleView | null }>({
    open: false,
    editing: null,
  });
  const [silencing, setSilencing] = useState<AlertRuleView | null>(null);
  const [channelEditor, setChannelEditor] = useState<{
    open: boolean;
    editing: AlertChannelView | null;
  }>({ open: false, editing: null });

  const reloadRules = useCallback(() => void rulesRead.reload(), [rulesRead.reload]);
  const reloadChannels = useCallback(() => void channelsRead.reload(), [channelsRead.reload]);
  const reloadDeliveries = useCallback(() => void deliveriesRead.reload(), [deliveriesRead.reload]);
  const notify = useCallback(
    (title: string, content: string) => modal.info({ title, content }),
    [modal.info],
  );
  const writes = useAlertWrites({
    onWriteFailure,
    notify,
    reloadRules,
    reloadChannels,
    reloadDeliveries,
  });

  const editRule = useCallback(
    (rule: AlertRuleView) => setEditor({ open: true, editing: rule }),
    [],
  );
  const silenceRule = useCallback((rule: AlertRuleView) => setSilencing(rule), []);
  const editChannel = useCallback(
    (channel: AlertChannelView) => setChannelEditor({ open: true, editing: channel }),
    [],
  );

  const { ruleColumns, channelColumns, eventColumns, deliveryColumns } = useAlertColumns({
    canWriteRules,
    canWriteChannels,
    busy: writes.busy,
    runPreview: writes.runPreview,
    editRule,
    silenceRule,
    removeRule: writes.removeRule,
    testChannel: writes.testChannel,
    editChannel,
    removeChannel: writes.removeChannel,
    resend: writes.resend,
  });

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
    busy: writes.busy,
    editor,
    setEditor,
    preview: writes.preview,
    setPreview: writes.setPreview,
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
