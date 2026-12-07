import { AlertOutlined } from '@ant-design/icons';
import { scrollToTop } from '../utils/scroll';
import { Card, Modal, Space } from 'antd';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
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
} from '../api/api';
import { escalatedFailure } from '../components/failurePolicy';
import type { Reporter } from '../components/FailureAlert';
import { useHashRoute } from '../hooks/useHashRoute';
import { usePagedRead } from '../hooks/usePagedRead';
import { t } from '../i18n/i18n';
import { usePermissions } from '../permissions/PermissionProvider';
import {
  alertChannelColumns,
  alertDeliveryColumns,
  alertEventColumns,
  alertRuleColumns,
} from './alerts/columns';
import { AlertsExtra, AlertsTabs } from './alerts/AlertsTabs';
import { ChannelEditor } from './alerts/ChannelEditor';
import { PreviewModal, type RulePreview } from './alerts/PreviewModal';
import { RuleEditor } from './alerts/RuleEditor';
import { SilenceDialog } from './alerts/SilenceDialog';
import { ScreenHead } from '../components/ScreenHead';

const ALERT_SECTIONS = ['rules', 'events', 'channels', 'deliveries'] as const;
type AlertSection = (typeof ALERT_SECTIONS)[number];
/** The events filter needs the whole rule list, not the rules table's current page. */
const RULE_FILTER_LIMIT = 200;

function alertSectionOf(value: string | undefined): AlertSection {
  return (ALERT_SECTIONS as readonly string[]).includes(value ?? '')
    ? (value as AlertSection)
    : 'rules';
}

function deliveryStatusOf(value: string | undefined): AlertDeliveryView['status'] | null {
  return value === 'PENDING' || value === 'SENT' || value === 'DEAD' ? value : null;
}

/**
 * The alert console: rules, their transition log, channels and the delivery queue. Every route is one the
 * backend already guards; the screen adds no evaluation, it only calls preview (the shared predicate core) and
 * shows what came back.
 *
 * <p>The tab is a hash segment (`#/alerts/events`), so a hand-over link opens the same tab and a reload
 * keeps it.
 */
export function AlertsScreen(props: { report: Reporter }) {
  const onReadFailure = props.report('alerts');
  const onWriteFailure = props.report('alerts-write');
  const permissions = usePermissions();
  const { segments, navigate } = useHashRoute('alerts');
  const tab = alertSectionOf(segments[1]);
  const selectTab = (next: string) => {
    navigate(alertSectionOf(next), true);
    scrollToTop();
  };
  const canWriteRules = permissions.can('MANAGE_ALERTS');
  const canWriteChannels = permissions.can('MANAGE_ALERT_CHANNELS');
  const [eventRule, setEventRule] = useState<string | null>(null);
  // Each tab's read keeps its answer next to its own table: rules and channels read with the screen, the
  // transition log and the delivery queue once their tab is opened, which is what `enabled` preserves.
  const [readFailures, setReadFailures] = useState<Partial<Record<AlertSection, Failure>>>({});
  const readFailuresRef = useRef<Partial<Record<AlertSection, Failure>>>({});
  const noteRead = useCallback(
    (key: AlertSection, failure: Failure | null) => {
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
        Modal.info({
          title: t('alerts.testResult'),
          content: answer.sent ? t('alerts.testSent') : answer.detail,
        });
      } finally {
        setBusy(false);
      }
    },
    [onWriteFailure],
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

  return (
    <>
      <ScreenHead code="shell.code.alerts" title="nav.alerts" />
      <Card
        title={
          <Space>
            <AlertOutlined />
            {t('alerts.title')}
          </Space>
        }
        extra={
          <AlertsExtra
            tab={tab}
            canWriteRules={canWriteRules}
            canWriteChannels={canWriteChannels}
            onCreateRule={() => setEditor({ open: true, editing: null })}
            onCreateChannel={() => setChannelEditor({ open: true, editing: null })}
            onRefresh={() =>
              void (tab === 'rules'
                ? rulesRead.reload()
                : tab === 'events'
                  ? eventsRead.reload()
                  : tab === 'channels'
                    ? channelsRead.reload()
                    : deliveriesRead.reload())
            }
          />
        }
      >
        <AlertsTabs
          tab={tab}
          onTab={selectTab}
          failures={readFailures}
          onRetry={(key) => {
            if (key === 'rules') {
              void rulesRead.reload();
            } else if (key === 'events') {
              void eventsRead.reload();
            } else if (key === 'channels') {
              void channelsRead.reload();
            } else {
              void deliveriesRead.reload();
            }
          }}
          rules={rules}
          ruleColumns={ruleColumns}
          onRulesPage={(current, size) => {
            rulesRead.setPageNo(current);
            rulesRead.setPageSize(size);
          }}
          events={events}
          eventColumns={eventColumns}
          onEventsPage={(current, size) => {
            eventsRead.setPageNo(current);
            eventsRead.setPageSize(size);
          }}
          eventRule={eventRule}
          onEventRuleChange={(ruleId) => {
            setEventRule(ruleId);
            eventsRead.setPageNo(1);
          }}
          ruleOptions={ruleFilter?.records ?? rules?.records ?? []}
          ruleOptionsTruncated={ruleFilter !== null && ruleFilter.total > ruleFilter.records.length}
          channels={channels}
          channelColumns={channelColumns}
          onChannelsPage={(current, size) => {
            channelsRead.setPageNo(current);
            channelsRead.setPageSize(size);
          }}
          deliveries={deliveries}
          visibleDeliveries={visibleDeliveries}
          deliveryStatus={deliveryStatus}
          onDeliveryStatusChange={(next) => {
            navigate(next === null ? 'deliveries' : `deliveries/status/${next}`, true);
          }}
          deliveryColumns={deliveryColumns}
          onDeliveriesPage={(current, size) => {
            deliveriesRead.setPageNo(current);
            deliveriesRead.setPageSize(size);
          }}
        />
      </Card>

      <RuleEditor
        open={editor.open}
        editing={editor.editing}
        channels={channels?.records ?? []}
        report={props.report}
        onClose={() => setEditor({ open: false, editing: null })}
        onSaved={() => {
          setEditor({ open: false, editing: null });
          void rulesRead.reload();
        }}
      />

      <ChannelEditor
        open={channelEditor.open}
        editing={channelEditor.editing}
        report={props.report}
        onClose={() => setChannelEditor({ open: false, editing: null })}
        onSaved={() => {
          setChannelEditor({ open: false, editing: null });
          void channelsRead.reload();
        }}
      />

      <SilenceDialog
        rule={silencing}
        report={props.report}
        onClose={() => setSilencing(null)}
        onSaved={() => {
          setSilencing(null);
          void rulesRead.reload();
        }}
      />

      <PreviewModal preview={preview} onClose={() => setPreview(null)} />
    </>
  );
}
