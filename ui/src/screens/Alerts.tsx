// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { AlertOutlined } from '@ant-design/icons';
import { Card, Space } from 'antd';
import { ScreenHead } from '../components/ScreenHead';
import { useHashRoute } from '../hooks/useHashRoute';
import { t } from '../i18n/i18n';
import { scrollToTop } from '../utils/scroll';
import { AlertsExtra, AlertsTabs } from './alerts/AlertsTabs';
import { ChannelEditor } from './alerts/ChannelEditor';
import { PreviewModal } from './alerts/PreviewModal';
import { RuleEditor } from './alerts/RuleEditor';
import { SilenceDialog } from './alerts/SilenceDialog';
import { useAlertsScreen } from './alerts/useAlertsScreen';

const ALERT_SECTIONS = ['rules', 'events', 'channels', 'deliveries', 'monitors'] as const;
type AlertSection = (typeof ALERT_SECTIONS)[number];

function alertSectionOf(value: string | undefined): AlertSection {
  return (ALERT_SECTIONS as readonly string[]).includes(value ?? '')
    ? (value as AlertSection)
    : 'rules';
}

/**
 * The alert console: rules, their transition log, channels and the delivery queue. Every route is one the
 * backend already guards; the screen adds no evaluation, it only calls preview (the shared predicate core) and
 * shows what came back.
 *
 * <p>The tab is a hash segment (`#/alerts/events`), so a hand-over link opens the same tab and a reload
 * keeps it.
 */
export function AlertsScreen() {
  const { segments, navigate } = useHashRoute('alerts');
  const tab = alertSectionOf(segments[1]);
  const selectTab = (next: string) => {
    navigate(alertSectionOf(next), true);
    scrollToTop();
  };
  const screen = useAlertsScreen(tab, segments, navigate);
  const {
    rules,
    events,
    channels,
    deliveries,
    eventRule,
    setEventRule,
    ruleFilter,
    rulesRead,
    eventsRead,
    channelsRead,
    deliveriesRead,
    reloadTab,
  } = screen;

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
            canWriteRules={screen.canWriteRules}
            canWriteChannels={screen.canWriteChannels}
            onCreateRule={() => screen.setEditor({ open: true, editing: null })}
            onCreateChannel={() => screen.setChannelEditor({ open: true, editing: null })}
            onRefresh={() => reloadTab(tab)}
          />
        }
      >
        <AlertsTabs
          tab={tab}
          onTab={selectTab}
          failures={screen.readFailures}
          onRetry={reloadTab}
          rules={rules}
          ruleColumns={screen.ruleColumns}
          onRulesPage={(current, size) => {
            rulesRead.setPageNo(current);
            rulesRead.setPageSize(size);
          }}
          events={events}
          eventColumns={screen.eventColumns}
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
          channelColumns={screen.channelColumns}
          onChannelsPage={(current, size) => {
            channelsRead.setPageNo(current);
            channelsRead.setPageSize(size);
          }}
          deliveries={deliveries}
          visibleDeliveries={screen.visibleDeliveries}
          deliveryStatus={screen.deliveryStatus}
          onDeliveryStatusChange={screen.onDeliveryStatusChange}
          deliveryColumns={screen.deliveryColumns}
          onDeliveriesPage={(current, size) => {
            deliveriesRead.setPageNo(current);
            deliveriesRead.setPageSize(size);
          }}
        />
      </Card>

      <RuleEditor
        open={screen.editor.open}
        editing={screen.editor.editing}
        channels={channels?.records ?? []}
        onClose={() => screen.setEditor({ open: false, editing: null })}
        onSaved={() => {
          screen.setEditor({ open: false, editing: null });
          void rulesRead.reload();
        }}
      />

      <ChannelEditor
        open={screen.channelEditor.open}
        editing={screen.channelEditor.editing}
        onClose={() => screen.setChannelEditor({ open: false, editing: null })}
        onSaved={() => {
          screen.setChannelEditor({ open: false, editing: null });
          void channelsRead.reload();
        }}
      />

      <SilenceDialog
        rule={screen.silencing}
        onClose={() => screen.setSilencing(null)}
        onSaved={() => {
          screen.setSilencing(null);
          void rulesRead.reload();
        }}
      />

      <PreviewModal preview={screen.preview} onClose={() => screen.setPreview(null)} />
    </>
  );
}
