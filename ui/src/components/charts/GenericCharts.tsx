// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Typography } from 'antd';
import { Chart } from '../Chart';
import type { ChartOption } from '../echarts';
import { chartTheme } from '../echarts';
import { useUiTheme } from '../../theme';
import { t } from '../../i18n/i18n';
import { axes, bucketData, pieOption, topThreePlusOther } from './homeChartOptions';

/** The KPI row's own label, kept here so the screen does not restate the catalogue. */
export function KpiLabel(props: { children: string }) {
  return (
    <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
      {props.children}
    </Typography.Text>
  );
}

/** A one-series bar chart over named buckets. The generic half of every distribution on a screen. */
export function BarChart(props: {
  rows: { name: string; value: number }[];
  ariaLabel: string;
  height?: number;
}) {
  const { mode } = useUiTheme();
  const theme = chartTheme(mode);
  const buckets = topThreePlusOther(props.rows, t('chart.other'));
  const option: ChartOption = {
    grid: { left: 8, right: 16, top: 16, bottom: 28, containLabel: true },
    tooltip: { trigger: 'axis' },
    xAxis: {
      type: 'category',
      data: buckets.map((row) => row.name),
      ...axes(theme).xAxis,
    },
    yAxis: { type: 'value', minInterval: 1, ...axes(theme).yAxis },
    series: [
      {
        type: 'bar',
        data: buckets.map((row) => ({
          value: row.value,
          ...(row.other ? { itemStyle: { color: theme.seriesPalette[3] } } : {}),
        })),
        barMaxWidth: 36,
        itemStyle: { borderRadius: [4, 4, 0, 0] },
      },
    ],
  };
  return (
    <Chart
      option={props.rows.length === 0 ? null : option}
      height={props.height ?? 240}
      emptyText={t('chart.empty')}
      ariaLabel={props.ariaLabel}
      data={bucketData(buckets)}
    />
  );
}

/** A named-bucket pie. The other generic half: shares of a whole, where the total is not the story. */
export function PieChart(props: {
  rows: { name: string; value: number }[];
  ariaLabel: string;
  height?: number;
}) {
  const { mode } = useUiTheme();
  const theme = chartTheme(mode);
  const buckets = topThreePlusOther(props.rows, t('chart.other'));
  const option = pieOption(
    theme,
    buckets.map((row) => ({
      name: row.name,
      value: row.value,
      ...(row.other ? { itemStyle: { color: theme.seriesPalette[3] } } : {}),
    })),
  );
  return (
    <Chart
      option={props.rows.length === 0 ? null : option}
      height={props.height ?? 240}
      emptyText={t('chart.empty')}
      ariaLabel={props.ariaLabel}
      data={bucketData(buckets)}
    />
  );
}
