// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Select, Space, Typography } from 'antd';
import type { TableProps } from 'antd';
import { PageBar } from '../../components/PageBar';
import { ReadableTable } from '../../components/ReadableTable';
import { InlineFailures } from '../../components/InlineFailures';
import type { AlertEventView, AlertRuleView, Failure, PageOf } from '../../api/api';
import { t } from '../../i18n/i18n';

export function EventsPane(props: {
  failure: Failure | undefined;
  onRetry: () => void;
  events: PageOf<AlertEventView> | null;
  eventColumns: TableProps<AlertEventView>['columns'];
  onEventsPage: (current: number, size: number) => void;
  eventRule: string | null;
  onEventRuleChange: (ruleId: string | null) => void;
  /** The whole rule list behind the filter, not the rules table's page. */
  ruleOptions: AlertRuleView[];
  /** True when the rule list is longer than the filter's read; the scope is stated beside it. */
  ruleOptionsTruncated: boolean;
}) {
  return (
    <Space orientation="vertical" size={8} style={{ width: '100%' }}>
      <InlineFailures failures={[props.failure]} onRetry={props.onRetry} />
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
          <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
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
        emptyText={
          props.eventRule !== null && props.events !== null && props.events.records.length === 0 ? (
            <Space orientation="vertical" size={8}>
              <Typography.Text>{t('alerts.events.filterNoMatch')}</Typography.Text>
              <Button size="small" onClick={() => props.onEventRuleChange(null)}>
                {t('common.clearFilter')}
              </Button>
            </Space>
          ) : (
            t('alerts.events.empty')
          )
        }
        columns={props.eventColumns}
        pagination={false}
        scroll={{ x: 1080 }}
        toolbarExtra={<PageBar page={props.events} marginTop={0} onChange={props.onEventsPage} />}
      />
    </Space>
  );
}
