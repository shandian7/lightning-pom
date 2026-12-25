// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Select, Space, Typography } from 'antd';
import type { TableProps } from 'antd';
import { PageBar } from '../../components/PageBar';
import { ReadableTable } from '../../components/ReadableTable';
import { InlineFailures } from '../../components/InlineFailures';
import type { AlertDeliveryView, Failure, PageOf } from '../../api/api';
import { t } from '../../i18n/i18n';
import { DeliveryStatusChart } from '../../components/charts/HomeCharts';

export function DeliveriesPane(props: {
  failure: Failure | undefined;
  onRetry: () => void;
  deliveries: PageOf<AlertDeliveryView> | null;
  visibleDeliveries: AlertDeliveryView[];
  deliveryStatus: AlertDeliveryView['status'] | null;
  onDeliveryStatusChange: (next: AlertDeliveryView['status'] | null) => void;
  deliveryColumns: TableProps<AlertDeliveryView>['columns'];
  onDeliveriesPage: (current: number, size: number) => void;
}) {
  return (
    <>
      <InlineFailures failures={[props.failure]} onRetry={props.onRetry} />
      <Space size={8} wrap>
        <Select
          allowClear
          aria-label={t('alerts.deliveries.filterStatus')}
          placeholder={t('alerts.deliveries.filterStatus')}
          style={{ minWidth: 170 }}
          value={props.deliveryStatus ?? undefined}
          onChange={(value) =>
            props.onDeliveryStatusChange(
              value === undefined ? null : (value as AlertDeliveryView['status']),
            )
          }
          options={[
            { value: 'PENDING', label: t('alerts.deliveries.status.PENDING') },
            { value: 'DEAD', label: t('alerts.deliveries.status.DEAD') },
            { value: 'SENT', label: t('alerts.deliveries.status.SENT') },
          ]}
        />
        {props.deliveryStatus !== null ? (
          <Button size="small" onClick={() => props.onDeliveryStatusChange(null)}>
            {t('common.clearFilter')}
          </Button>
        ) : null}
        {props.deliveryStatus !== null && props.deliveries !== null ? (
          <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
            {t('alerts.deliveries.filterScoped', {
              matched: props.visibleDeliveries.length,
              total: props.deliveries.records.length,
            })}
          </Typography.Text>
        ) : null}
      </Space>
      <DeliveryStatusChart deliveries={props.deliveries?.records ?? []} />
      <ReadableTable<AlertDeliveryView>
        tableId="alerts-deliveries"
        rowKey="id"
        size="small"
        loading={props.deliveries === null}
        reading={
          props.deliveries === null
            ? null
            : props.visibleDeliveries.length === 0 &&
                props.deliveryStatus !== null &&
                props.deliveries.records.length > 0
              ? []
              : props.visibleDeliveries
        }
        unreadText={t('alerts.deliveries.unread')}
        emptyText={
          props.deliveryStatus !== null && props.visibleDeliveries.length === 0
            ? t('alerts.deliveries.filterNoMatch')
            : t('alerts.deliveries.empty')
        }
        columns={props.deliveryColumns}
        pagination={false}
        scroll={{ x: 830 }}
        toolbarExtra={
          <PageBar page={props.deliveries} marginTop={0} onChange={props.onDeliveriesPage} />
        }
      />
    </>
  );
}
