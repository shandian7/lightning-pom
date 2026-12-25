// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { FONT_MONO } from '../../theme';
import { t } from '../../i18n/i18n';
import type { ChartOption } from '../echarts';
import type { chartTheme } from '../echarts';

/** The axes every chart shares, so one chart does not ship a second visual dialect. */
export function axes(theme: ReturnType<typeof chartTheme>) {
  return {
    xAxis: {
      axisLine: { lineStyle: { color: theme.splitLine } },
      // `2026-11-03` is a tenth of the width of a day cell on a 30-day chart; show `11-03` and let
      // ECharts drop the labels that still collide rather than clipping them mid-year.
      axisLabel: {
        color: theme.subtleInk,
        fontFamily: FONT_MONO,
        fontSize: 11,
        hideOverlap: true,
        formatter: (value: string) => (value.length >= 10 ? value.slice(5) : value),
      },
      splitLine: { show: false },
    },
    yAxis: {
      axisLine: { show: false },
      axisLabel: { color: theme.subtleInk, fontFamily: FONT_MONO, fontSize: 11 },
      splitLine: { lineStyle: { color: theme.splitLine, type: 'dashed' } },
    },
  };
}

/** The table form behind every named-bucket chart: the same rows the bars or slices draw. */
export function bucketData(buckets: { name: string; value: number }[]) {
  return {
    columns: [
      { title: t('home.chart.label'), dataIndex: 'name' },
      { title: t('home.chart.count'), dataIndex: 'value' },
    ],
    rows: buckets.map((row) => ({ name: row.name, value: row.value })),
  };
}

/** A pie shares one construction: ring size, tooltip and silent slices; only the slice colours differ. */
export function pieOption(
  theme: ReturnType<typeof chartTheme>,
  data: { name: string; value: number; itemStyle?: { color: string | undefined } }[],
): ChartOption {
  return {
    tooltip: { trigger: 'item' },
    legend: { bottom: 0, icon: 'roundRect', itemWidth: 10, textStyle: { color: theme.subtleInk } },
    series: [
      {
        type: 'pie',
        itemStyle: { borderColor: theme.tooltipBg, borderWidth: 2 },
        radius: ['45%', '68%'],
        center: ['50%', '44%'],
        // The legend names the slices; a second label under each one only repeats it.
        label: { show: false },
        data,
      },
    ],
  };
}

/**
 * A named-bucket chart keeps at most three buckets on the mint ramp; the tail folds into a zinc "other"
 * (palette slot 7), so a long tail cannot turn the chart into a rainbow. The "other" bucket is flagged so
 * the series can pin it to the zinc slot instead of eating the ramp by index.
 */
export function topThreePlusOther(rows: { name: string; value: number }[], otherLabel: string) {
  const sorted = [...rows].sort((left, right) => right.value - left.value);
  const top = sorted.slice(0, 3).map((row) => ({ ...row, other: false }));
  const rest = sorted.slice(3).reduce((sum, row) => sum + row.value, 0);
  return rest > 0 ? [...top, { name: otherLabel, value: rest, other: true }] : top;
}
