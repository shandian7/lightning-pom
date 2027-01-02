// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Tabs } from 'antd';
import { PageBar } from '../../components/PageBar';
import { ReadableTable } from '../../components/ReadableTable';
import { InlineFailures } from '../../components/InlineFailures';
import type { TableProps } from 'antd';
import type {
  AlertChannelView,
  AlertDeliveryView,
  AlertEventView,
  AlertRuleView,
  Failure,
  PageOf,
} from '../../api/api';
import { t } from '../../i18n/i18n';
import { AlertSeverityChart } from '../../components/charts/HomeCharts';
import { DeliveriesPane } from './DeliveriesPane';
import { EventsPane } from './EventsPane';
import { MonitorsPane } from './MonitorsPane';

export { AlertsExtra } from './AlertsExtra';

type PageSetter = (current: number, size: number) => void;

export type AlertTabKey = 'rules' | 'events' | 'channels' | 'deliveries' | 'monitors';

/**
 * The four alert tabs. Each pane is the same shape - a table over one server page plus its pager - and
 * the events pane adds the rule filter in front. The columns arrive prebuilt; the pagers write straight
 * back into the screen's page state, which is what re-reads from the server. A refused read stays beside
 * the table it emptied, with the retry that re-issues that same read.
 */
export function AlertsTabs(props: {
  tab: string;
  onTab: (key: string) => void;
  failures: Partial<Record<AlertTabKey, Failure>>;
  onRetry: (key: AlertTabKey) => void;
  rules: PageOf<AlertRuleView> | null;
  ruleColumns: TableProps<AlertRuleView>['columns'];
  onRulesPage: PageSetter;
  events: PageOf<AlertEventView> | null;
  eventColumns: TableProps<AlertEventView>['columns'];
  onEventsPage: PageSetter;
  eventRule: string | null;
  onEventRuleChange: (ruleId: string | null) => void;
  /** The whole rule list behind the filter, not the rules table's page. */
  ruleOptions: AlertRuleView[];
  /** True when the rule list is longer than the filter's read; the scope is stated beside it. */
  ruleOptionsTruncated: boolean;
  channels: PageOf<AlertChannelView> | null;
  channelColumns: TableProps<AlertChannelView>['columns'];
  onChannelsPage: PageSetter;
  deliveries: PageOf<AlertDeliveryView> | null;
  visibleDeliveries: AlertDeliveryView[];
  deliveryStatus: AlertDeliveryView['status'] | null;
  onDeliveryStatusChange: (next: AlertDeliveryView['status'] | null) => void;
  deliveryColumns: TableProps<AlertDeliveryView>['columns'];
  onDeliveriesPage: PageSetter;
}) {
  return (
    <Tabs
      activeKey={props.tab}
      onChange={props.onTab}
      items={[
        {
          key: 'rules',
          label: t('alerts.tab.rules'),
          children: (
            <>
              <InlineFailures
                failures={[props.failures.rules]}
                onRetry={() => props.onRetry('rules')}
              />
              <AlertSeverityChart rules={props.rules?.records ?? []} />
              <ReadableTable<AlertRuleView>
                tableId="alerts-rules"
                rowKey="id"
                size="small"
                loading={props.rules === null}
                reading={props.rules?.records ?? null}
                unreadText={t('alerts.rules.unread')}
                emptyText={t('alerts.rules.empty')}
                columns={props.ruleColumns}
                pagination={false}
                scroll={{ x: 980 }}
                toolbarExtra={
                  <PageBar page={props.rules} marginTop={0} onChange={props.onRulesPage} />
                }
              />
            </>
          ),
        },
        {
          key: 'events',
          label: t('alerts.tab.events'),
          children: (
            <EventsPane
              failure={props.failures.events}
              onRetry={() => props.onRetry('events')}
              events={props.events}
              eventColumns={props.eventColumns}
              onEventsPage={props.onEventsPage}
              eventRule={props.eventRule}
              onEventRuleChange={props.onEventRuleChange}
              ruleOptions={props.ruleOptions}
              ruleOptionsTruncated={props.ruleOptionsTruncated}
            />
          ),
        },
        {
          key: 'channels',
          label: t('alerts.tab.channels'),
          children: (
            <>
              <InlineFailures
                failures={[props.failures.channels]}
                onRetry={() => props.onRetry('channels')}
              />
              <ReadableTable<AlertChannelView>
                tableId="alerts-channels"
                rowKey="id"
                size="small"
                loading={props.channels === null}
                reading={props.channels?.records ?? null}
                unreadText={t('alerts.channels.unread')}
                emptyText={t('alerts.channels.empty')}
                columns={props.channelColumns}
                pagination={false}
                scroll={{ x: 850 }}
                toolbarExtra={
                  <PageBar page={props.channels} marginTop={0} onChange={props.onChannelsPage} />
                }
              />
            </>
          ),
        },
        {
          key: 'monitors',
          label: t('alerts.tab.monitors'),
          children: <MonitorsPane />,
        },
        {
          key: 'deliveries',
          label: t('alerts.tab.deliveries'),
          children: (
            <DeliveriesPane
              failure={props.failures.deliveries}
              onRetry={() => props.onRetry('deliveries')}
              deliveries={props.deliveries}
              visibleDeliveries={props.visibleDeliveries}
              deliveryStatus={props.deliveryStatus}
              onDeliveryStatusChange={props.onDeliveryStatusChange}
              deliveryColumns={props.deliveryColumns}
              onDeliveriesPage={props.onDeliveriesPage}
            />
          ),
        },
      ]}
    />
  );
}
