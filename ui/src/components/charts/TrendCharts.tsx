// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Chart } from '../Chart';
import type { ChartOption } from '../echarts';
import { chartTheme } from '../echarts';
import { useUiTheme } from '../../theme';
import { t } from '../../i18n/i18n';
import type { Agent, AgentLabel, UsageDay } from '../../api/api';
import { axes, pieOption } from './homeChartOptions';

/**
 * The tenant's build / transfer / alert timeline. A stacked area rather than three lines: the question an
 * operator asks is "is the noise growing", and the stack answers it without three legends competing.
 */
export function TrendChart(props: { timeline: UsageDay[]; days: number; height?: number }) {
  const { mode } = useUiTheme();
  const theme = chartTheme(mode);
  const total = props.timeline.reduce(
    (sum, day) => sum + day.builds + day.transfers + day.alerts,
    0,
  );
  const option: ChartOption = {
    // The legend is pinned to the top-left and the plot starts below it: an all-zero timeline draws its
    // line along the top of the plot, and a default-positioned legend would sit on that line.
    grid: { left: 8, right: 16, top: 44, bottom: 28, containLabel: true },
    tooltip: { trigger: 'axis' },
    legend: {
      top: 0,
      left: 0,
      data: [t('usage.builds'), t('usage.transfers'), t('usage.alerts')],
      textStyle: { color: theme.subtleInk },
    },
    xAxis: {
      type: 'category',
      boundaryGap: false,
      data: props.timeline.map((day) => day.day),
      ...axes(theme).xAxis,
    },
    yAxis: { type: 'value', minInterval: 1, ...axes(theme).yAxis },
    series: [
      {
        name: t('usage.builds'),
        type: 'line',
        stack: 'total',
        areaStyle: { opacity: 0.08 },
        smooth: false,
        lineStyle: { width: 2 },
        showSymbol: false,
        data: props.timeline.map((day) => day.builds),
      },
      {
        name: t('usage.transfers'),
        type: 'line',
        stack: 'total',
        areaStyle: { opacity: 0.08 },
        smooth: false,
        lineStyle: { width: 2 },
        showSymbol: false,
        data: props.timeline.map((day) => day.transfers),
      },
      {
        name: t('usage.alerts'),
        type: 'line',
        stack: 'total',
        areaStyle: { opacity: 0.08 },
        smooth: false,
        lineStyle: { width: 2 },
        showSymbol: false,
        data: props.timeline.map((day) => day.alerts),
      },
    ],
  };
  return (
    <Chart
      option={props.timeline.length === 0 || total === 0 ? null : option}
      height={props.height ?? 300}
      emptyText={t('chart.idle')}
      ariaLabel={t('home.chart.trend', { days: props.days })}
      data={{
        columns: [
          { title: t('usage.day'), dataIndex: 'day' },
          { title: t('usage.builds'), dataIndex: 'builds' },
          { title: t('usage.transfers'), dataIndex: 'transfers' },
          { title: t('usage.alerts'), dataIndex: 'alerts' },
        ],
        rows: props.timeline.map((day) => ({
          day: day.day,
          builds: day.builds,
          transfers: day.transfers,
          alerts: day.alerts,
        })),
      }}
    />
  );
}

/** Machines per label. The label filter is the console's own grouping, so this is the chart that answers it. */
export function FleetByLabelChart(props: { labels: AgentLabel[] }) {
  const { mode } = useUiTheme();
  const theme = chartTheme(mode);
  const counts = new Map<string, number>();
  for (const label of props.labels) {
    const key = `${label.key}=${label.value}`;
    counts.set(key, (counts.get(key) ?? 0) + 1);
  }
  // A classification chart keeps at most three named buckets on the mint ramp; everything past the
  // third folds into a zinc "other" (palette slot 7), so a long tail cannot turn the chart rainbow.
  const sorted = [...counts.entries()].sort((left, right) => right[1] - left[1]);
  const top = sorted.slice(0, 3);
  const restCount = sorted.slice(3).reduce((sum, [, count]) => sum + count, 0);
  const entries: [string, number][] = restCount > 0 ? [...top, [t('chart.other'), restCount]] : top;
  const option: ChartOption = {
    grid: { left: 8, right: 16, top: 16, bottom: 28, containLabel: true },
    tooltip: { trigger: 'axis' },
    xAxis: {
      type: 'category',
      data: entries.map(([key]) => key),
      ...axes(theme).xAxis,
      // A label is `key=value`; straight across, the long ones would be dropped by hideOverlap.
      axisLabel: { ...axes(theme).xAxis.axisLabel, rotate: 20 },
      axisTick: { alignWithLabel: true },
    },
    yAxis: { type: 'value', minInterval: 1, ...axes(theme).yAxis },
    series: [
      {
        type: 'bar',
        name: t('home.chart.fleet'),
        data: entries.map(([, count], index) => ({
          value: count,
          itemStyle: index >= 3 ? { color: theme.seriesPalette[3] } : undefined,
        })),
        barMaxWidth: 32,
        itemStyle: { borderRadius: [4, 4, 0, 0] },
      },
    ],
  };
  return (
    <Chart
      option={entries.length === 0 ? null : option}
      height={260}
      emptyText={t('chart.empty')}
      ariaLabel={t('home.chart.fleet')}
      data={{
        columns: [
          { title: t('home.chart.label'), dataIndex: 'label' },
          { title: t('home.chart.count'), dataIndex: 'count' },
        ],
        rows: entries.map(([label, count]) => ({ label, count })),
      }}
    />
  );
}

/** Tallies the four heartbeat states from machine rows; the list-shaped half of {@link HeartbeatChart}. */
function freshnessOf(agents: Agent[], staleMinutes: number): HeartbeatCounts {
  const now = Date.now();
  const floor = staleMinutes * 60_000;
  let active = 0;
  let stale = 0;
  let never = 0;
  let revoked = 0;
  for (const agent of agents) {
    if (agent.revokedAtEpochMillis !== null) {
      revoked += 1;
    } else if (agent.lastSeenAtEpochMillis === null) {
      never += 1;
    } else if (now - agent.lastSeenAtEpochMillis <= floor) {
      active += 1;
    } else {
      stale += 1;
    }
  }
  return { active, stale, never, revoked };
}

/** The four heartbeat answers, in the shape a summary can supply without its rows. */
export type HeartbeatCounts = {
  active: number;
  stale: number;
  never: number;
  revoked: number;
};

/**
 * Heartbeat freshness: active, stale, revoked and never-seen are four different answers, not one "down".
 *
 * <p>Two inputs, one chart. `Agents` holds the rows, so it sends them and this function tallies; the front
 * page holds counts, because reading two hundred machines to draw four slices was the cost this screen set
 * out to remove. The buckets mean the same thing either way.
 */
export function HeartbeatChart(props: {
  agents?: Agent[];
  staleMinutes?: number;
  counts?: HeartbeatCounts;
}) {
  const { mode } = useUiTheme();
  const theme = chartTheme(mode);
  const counted = props.counts ?? freshnessOf(props.agents ?? [], props.staleMinutes ?? 15);
  const { active, stale, never, revoked } = counted;
  // Heartbeat is a status read, so each slice is pinned to its semantic slot (active is well, stale
  // needs attention, never-seen is informational, revoked is dead) rather than eating the palette by index.
  const rows = (
    [
      { key: t('home.heartbeat.active'), slot: 'success', value: active },
      { key: t('home.heartbeat.stale'), slot: 'warning', value: stale },
      { key: t('home.heartbeat.never'), slot: 'info', value: never },
      { key: t('home.heartbeat.revoked'), slot: 'error', value: revoked },
    ] as const
  ).filter((row) => row.value > 0);
  const option = pieOption(
    theme,
    rows.map((row) => ({
      name: row.key,
      value: row.value,
      itemStyle: { color: theme.semantic[row.slot] },
    })),
  );
  return (
    <Chart
      option={rows.length === 0 ? null : option}
      height={260}
      emptyText={t('chart.empty')}
      ariaLabel={t('home.chart.heartbeat')}
      data={{
        columns: [
          { title: t('common.status'), dataIndex: 'status' },
          { title: t('home.chart.count'), dataIndex: 'count' },
        ],
        rows: rows.map((row) => ({ status: row.key, count: row.value })),
      }}
    />
  );
}
