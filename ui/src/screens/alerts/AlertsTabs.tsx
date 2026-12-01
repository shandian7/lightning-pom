import { PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { Button, Select, Space, Tabs, Typography } from 'antd';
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
import { AlertSeverityChart, DeliveryStatusChart } from '../../components/charts/HomeCharts';

type PageSetter = (current: number, size: number) => void;

export type AlertTabKey = 'rules' | 'events' | 'channels' | 'deliveries';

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
            <Space orientation="vertical" size={8} style={{ width: '100%' }}>
              <InlineFailures
                failures={[props.failures.events]}
                onRetry={() => props.onRetry('events')}
              />
              <Space size={8} wrap>
                <Select
                  allowClear
                  showSearch
                  optionFilterProp="label"
                  aria-label={t('alerts.filterRule')}
                  placeholder={t('alerts.filterRule')}
                  style={{ width: 320 }}
                  value={props.eventRule}
                  onChange={props.onEventRuleChange}
                  options={props.ruleOptions.map((rule) => ({
                    value: rule.id,
                    label: rule.name,
                  }))}
                />
                {props.ruleOptionsTruncated ? (
                  <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                    {t('alerts.filterRuleScope', { shown: props.ruleOptions.length })}
                  </Typography.Text>
                ) : null}
              </Space>
              <ReadableTable<AlertEventView>
                tableId="alerts-events"
                rowKey="id"
                size="small"
                loading={props.events === null}
                reading={props.events?.records ?? null}
                unreadText={t('alerts.events.unread')}
                emptyText={t('alerts.events.empty')}
                columns={props.eventColumns}
                pagination={false}
                scroll={{ x: 1080 }}
                toolbarExtra={
                  <PageBar page={props.events} marginTop={0} onChange={props.onEventsPage} />
                }
              />
            </Space>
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
          key: 'deliveries',
          label: t('alerts.tab.deliveries'),
          children: (
            <>
              <InlineFailures
                failures={[props.failures.deliveries]}
                onRetry={() => props.onRetry('deliveries')}
              />
              <DeliveryStatusChart deliveries={props.deliveries?.records ?? []} />
              <ReadableTable<AlertDeliveryView>
                tableId="alerts-deliveries"
                rowKey="id"
                size="small"
                loading={props.deliveries === null}
                reading={props.deliveries?.records ?? null}
                unreadText={t('alerts.deliveries.unread')}
                emptyText={t('alerts.deliveries.empty')}
                columns={props.deliveryColumns}
                pagination={false}
                scroll={{ x: 830 }}
                toolbarExtra={
                  <PageBar
                    page={props.deliveries}
                    marginTop={0}
                    onChange={props.onDeliveriesPage}
                  />
                }
              />
            </>
          ),
        },
      ]}
    />
  );
}

/** The header actions that follow the active tab: one create per writable domain, and the tab's own refresh. */
export function AlertsExtra(props: {
  tab: string;
  canWriteRules: boolean;
  canWriteChannels: boolean;
  onCreateRule: () => void;
  onCreateChannel: () => void;
  onRefresh: () => void;
}) {
  return (
    <Space>
      {props.tab === 'rules' ? (
        <Button
          type="primary"
          icon={<PlusOutlined />}
          disabled={!props.canWriteRules}
          onClick={props.onCreateRule}
        >
          {t('alerts.action.create')}
        </Button>
      ) : null}
      {props.tab === 'channels' ? (
        <Button
          type="primary"
          icon={<PlusOutlined />}
          disabled={!props.canWriteChannels}
          onClick={props.onCreateChannel}
        >
          {t('alerts.action.createChannel')}
        </Button>
      ) : null}
      <Button icon={<ReloadOutlined />} onClick={props.onRefresh}>
        {t('common.refresh')}
      </Button>
    </Space>
  );
}
