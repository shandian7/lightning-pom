import { Typography } from 'antd';
import { Chart } from '../Chart';
import type { ChartOption } from '../echarts';
import { chartTheme } from '../echarts';
import { FONT_MONO, useUiTheme } from '../../theme';
import { t } from '../../i18n/i18n';
import type { Agent, AgentLabel, AlertDeliveryView, AlertRuleView, UsageDay } from '../../api/api';

/** The axes every chart shares, so one chart does not ship a second visual dialect. */
function axes(theme: ReturnType<typeof chartTheme>) {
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

/**
 * A named-bucket chart keeps at most three buckets on the mint ramp; the tail folds into a zinc "other"
 * (palette slot 7), so a long tail cannot turn the chart into a rainbow. The "other" bucket is flagged so
 * the series can pin it to the zinc slot instead of eating the ramp by index.
 */
function topThreePlusOther(rows: { name: string; value: number }[], otherLabel: string) {
  const sorted = [...rows].sort((left, right) => right.value - left.value);
  const top = sorted.slice(0, 3).map((row) => ({ ...row, other: false }));
  const rest = sorted.slice(3).reduce((sum, row) => sum + row.value, 0);
  return rest > 0 ? [...top, { name: otherLabel, value: rest, other: true }] : top;
}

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
  const option: ChartOption = {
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
        data: rows.map((row) => ({
          name: row.key,
          value: row.value,
          itemStyle: { color: theme.semantic[row.slot] },
        })),
      },
    ],
  };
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
  const option: ChartOption = {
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
        data: rows.map((row) => ({
          name: row.label,
          value: row.count,
          itemStyle: { color: theme.semantic[severitySlot[row.severity]] },
        })),
      },
    ],
  };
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
          itemStyle: row.other ? { color: theme.seriesPalette[3] } : undefined,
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
      data={{
        columns: [
          { title: t('home.chart.label'), dataIndex: 'name' },
          { title: t('home.chart.count'), dataIndex: 'value' },
        ],
        rows: buckets.map((row) => ({ name: row.name, value: row.value })),
      }}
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
  const option: ChartOption = {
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
        data: buckets.map((row) => ({
          name: row.name,
          value: row.value,
          itemStyle: row.other ? { color: theme.seriesPalette[3] } : undefined,
        })),
      },
    ],
  };
  return (
    <Chart
      option={props.rows.length === 0 ? null : option}
      height={props.height ?? 240}
      emptyText={t('chart.empty')}
      ariaLabel={props.ariaLabel}
      data={{
        columns: [
          { title: t('home.chart.label'), dataIndex: 'name' },
          { title: t('home.chart.count'), dataIndex: 'value' },
        ],
        rows: buckets.map((row) => ({ name: row.name, value: row.value })),
      }}
    />
  );
}
