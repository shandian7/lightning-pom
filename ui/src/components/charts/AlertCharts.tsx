// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Chart } from '../Chart';
import type { ChartOption } from '../echarts';
import { chartTheme } from '../echarts';
import { useUiTheme } from '../../theme';
import { t } from '../../i18n/i18n';
import type { AlertDeliveryView, AlertRuleView } from '../../api/api';
import { axes, pieOption } from './homeChartOptions';

/** The catalogue keys behind the alert enums, so a slice never shows a backend word in a Chinese screen. */
const SEVERITY_KEY = {
  CRITICAL: 'alerts.severity.CRITICAL',
  WARNING: 'alerts.severity.WARNING',
  INFO: 'alerts.severity.INFO',
} as const;
const DELIVERY_KEY = {
  PENDING: 'alerts.delivery.PENDING',
  SENT: 'alerts.delivery.SENT',
  DEAD: 'alerts.delivery.DEAD',
} as const;

/** Rule counts per severity, the aggregate half of {@link AlertSeverityChart}. */
export type SeverityCounts = { CRITICAL: number; WARNING: number; INFO: number };

/** Rules by severity. Severity is the rule's own field, so this is a read of the roster, not a judgement. */
export function AlertSeverityChart(props: { rules?: AlertRuleView[]; counts?: SeverityCounts }) {
  const { mode } = useUiTheme();
  const theme = chartTheme(mode);
  const order = ['CRITICAL', 'WARNING', 'INFO'] as const;
  const counts: SeverityCounts = props.counts ?? { CRITICAL: 0, WARNING: 0, INFO: 0 };
  if (props.counts === undefined) {
    for (const rule of props.rules ?? []) {
      if (rule.severity === 'CRITICAL' || rule.severity === 'WARNING' || rule.severity === 'INFO') {
        counts[rule.severity] += 1;
      }
    }
  }
  const rows = order
    .filter((severity) => counts[severity] > 0)
    .map((severity) => ({
      severity,
      // The enum word is the backend's; the operator reads the catalogue's own name for it.
      label: t(SEVERITY_KEY[severity]),
      count: counts[severity],
    }));
  // Severity is a status, so each slice is pinned to its semantic slot rather than eating the palette
  // by index; the palette reorder must not be able to move a colour onto the wrong severity.
  const severitySlot = { CRITICAL: 'error', WARNING: 'warning', INFO: 'info' } as const;
  const option = pieOption(
    theme,
    rows.map((row) => ({
      name: row.label,
      value: row.count,
      itemStyle: { color: theme.semantic[severitySlot[row.severity]] },
    })),
  );
  return (
    <Chart
      option={rows.length === 0 ? null : option}
      height={240}
      emptyText={t('chart.empty')}
      ariaLabel={t('home.chart.severity')}
      data={{
        columns: [
          { title: t('alerts.column.severity'), dataIndex: 'label' },
          { title: t('home.chart.count'), dataIndex: 'count' },
        ],
        rows,
      }}
    />
  );
}

/** Delivery counts per status, the aggregate half of {@link DeliveryStatusChart}. */
export type DeliveryCounts = { PENDING: number; SENT: number; DEAD: number };

/** Deliveries by status: pending is work not yet done, dead is work that will never finish on its own. */
export function DeliveryStatusChart(props: {
  deliveries?: AlertDeliveryView[];
  counts?: DeliveryCounts;
}) {
  const { mode } = useUiTheme();
  const theme = chartTheme(mode);
  const order = ['PENDING', 'SENT', 'DEAD'] as const;
  const counts: DeliveryCounts = props.counts ?? { PENDING: 0, SENT: 0, DEAD: 0 };
  if (props.counts === undefined) {
    for (const delivery of props.deliveries ?? []) {
      if (
        delivery.status === 'PENDING' ||
        delivery.status === 'SENT' ||
        delivery.status === 'DEAD'
      ) {
        counts[delivery.status] += 1;
      }
    }
  }
  const rows = order
    .filter((status) => counts[status] > 0)
    .map((status) => ({
      status,
      label: t(DELIVERY_KEY[status]),
      count: counts[status],
    }));
  // Delivery status is a status: sent is success, pending is work still waiting (warning), dead is
  // error. Pinned per slice so the palette reorder cannot shift a colour onto the wrong bucket.
  const statusSlot = { PENDING: 'warning', SENT: 'success', DEAD: 'error' } as const;
  const option: ChartOption = {
    grid: { left: 8, right: 16, top: 16, bottom: 28, containLabel: true },
    tooltip: { trigger: 'axis' },
    xAxis: { type: 'category', data: rows.map((row) => row.label), ...axes(theme).xAxis },
    yAxis: { type: 'value', minInterval: 1, ...axes(theme).yAxis },
    series: [
      {
        type: 'bar',
        data: rows.map((row) => ({
          value: row.count,
          itemStyle: { color: theme.semantic[statusSlot[row.status]] },
        })),
        barMaxWidth: 40,
        itemStyle: { borderRadius: [4, 4, 0, 0] },
      },
    ],
  };
  return (
    <Chart
      option={rows.length === 0 ? null : option}
      height={240}
      emptyText={t('chart.empty')}
      ariaLabel={t('home.chart.delivery')}
      data={{
        columns: [
          { title: t('alerts.column.status'), dataIndex: 'label' },
          { title: t('home.chart.count'), dataIndex: 'count' },
        ],
        rows,
      }}
    />
  );
}
