// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Empty, Table } from 'antd';
import type { TableProps } from 'antd';
import { useEffect, useRef, useState } from 'react';
import { chartTheme, echarts, type ChartOption } from './echarts';
import { useUiTheme } from '../theme';
import { t } from '../i18n/i18n';

/** The entry animation is decoration; an operator who asks for less motion gets none of it. */
const reducedMotion = (): boolean =>
  typeof window !== 'undefined' && window.matchMedia('(prefers-reduced-motion: reduce)').matches;

function deepEqual(a: unknown, b: unknown): boolean {
  if (Object.is(a, b)) {
    return true;
  }
  // A function (a chart axis formatter, rebuilt every render) is opaque: treating it as equal keeps the
  // stableisation from spinning on it, while the rest of the option is still compared by value.
  if (typeof a === 'function' || typeof b === 'function') {
    return true;
  }
  if (typeof a !== 'object' || a === null || typeof b !== 'object' || b === null) {
    return false;
  }
  if (Array.isArray(a) !== Array.isArray(b)) {
    return false;
  }
  const left = a as Record<string, unknown>;
  const right = b as Record<string, unknown>;
  const aKeys = Object.keys(left);
  const bKeys = Object.keys(right);
  if (aKeys.length !== bKeys.length) {
    return false;
  }
  return aKeys.every((key) => deepEqual(left[key], right[key]));
}

/**
 * A stable identity for an option object: a caller that rebuilds an equal option every render (a live
 * refresh tick) must not replay the chart. Comparing by value costs less than serialising, and unlike a
 * effect dependency on `JSON.stringify(...)` it keeps the dependency an actual reference.
 */
function useStableOption(option: ChartOption | null): ChartOption | null {
  const held = useRef<ChartOption | null>(option);
  if (!deepEqual(held.current, option)) {
    held.current = option;
  }
  return held.current;
}

/**
 * One ECharts canvas for the console.
 *
 * <p>The wrapper owns the lifecycle ECharts needs and nothing else: init when the canvas mounts, `setOption`
 * on change (a full replace, so a series that disappears from the data does not linger), resize with its
 * container, dispose on unmount, and a palette/ink resolved from the console's theme tokens so a chart does
 * not go dark-mode-blind.
 *
 * <p>A canvas is invisible to a screen reader, so the wrapper is `role="img"` with a sentence that says what
 * the chart shows, and the caller can hand the same numbers as `data` - rendered as a collapsible table under
 * the canvas, which is the keyboard-readable equivalent rather than a tooltip nobody can reach.
 */
export function Chart(props: {
  option: ChartOption | null;
  /** One sentence for {@code aria-label}: "近 30 天构建/传输/告警趋势". */
  ariaLabel: string;
  /** The chart's own numbers as rows, for the collapsible data table. */
  data?: {
    columns: TableProps<Record<string, unknown>>['columns'];
    rows: Record<string, unknown>[];
  };
  height?: number;
  onEvents?: Record<string, (params: unknown) => void>;
  className?: string;
  /** Shown instead of the canvas when there is nothing to draw (a refused or unread read). */
  emptyText?: string;
}) {
  const { mode } = useUiTheme();
  const container = useRef<HTMLDivElement>(null);
  const instance = useRef<echarts.ECharts | null>(null);
  const option = useStableOption(props.option);
  // The collapsible data table is the canvas's keyboard-readable twin, not always-on content: mounting a
  // real antd Table per chart on first paint put six hidden tables in the DOM before anyone asked for one.
  const [dataOpen, setDataOpen] = useState(false);

  useEffect(() => {
    if (container.current === null) {
      return undefined;
    }
    const chart = echarts.init(container.current);
    instance.current = chart;
    const observer = new ResizeObserver(() => chart.resize());
    observer.observe(container.current);
    return () => {
      observer.disconnect();
      chart.dispose();
      instance.current = null;
    };
  }, []);

  useEffect(() => {
    const chart = instance.current;
    if (chart === null) {
      return;
    }
    if (option === null) {
      // An empty read paints over the canvas, so the previous drawing has to go first: a blank card
      // with yesterday's bars behind the empty state reads as a stale chart, not an absent one.
      chart.clear();
      return;
    }
    const theme = chartTheme(mode);
    chart.setOption(
      {
        color: theme.seriesPalette,
        backgroundColor: 'transparent',
        textStyle: { color: theme.ink, fontFamily: 'inherit' },
        animationDuration: reducedMotion() ? 0 : 400,
        animationEasing: 'cubicOut',
        ...option,
        // The caller's tooltip (its trigger, its items) wins, but the theme's surface stays: otherwise a
        // `tooltip: { trigger: 'axis' }` replaces the whole object and the dark console gets a white box.
        tooltip: {
          backgroundColor: theme.tooltipBg,
          borderWidth: 0,
          padding: [8, 12],
          textStyle: { color: theme.ink, fontSize: 'var(--lp-font-xs)' },
          extraCssText: 'box-shadow: var(--lp-card-shadow); border-radius: 8px;',
          ...(option.tooltip ?? {}),
        },
      },
      { notMerge: true },
    );
  }, [mode, option]);

  useEffect(() => {
    const chart = instance.current;
    if (chart === null || props.onEvents === undefined) {
      return undefined;
    }
    for (const [event, handler] of Object.entries(props.onEvents)) {
      chart.on(event, handler as (...args: unknown[]) => void);
    }
    return () => {
      for (const event of Object.keys(props.onEvents ?? {})) {
        chart.off(event);
      }
    };
  }, [props.onEvents]);

  const height = props.height ?? 280;
  const empty = props.option === null;

  return (
    <figure className={`lp-chart ${props.className ?? ''}`} style={{ margin: 'var(--lp-space-0)' }}>
      {/* The holder is mounted on the first render, before the screen's first read lands. Initialising
          ECharts in an effect with no dependencies is only sound while that holder exists at mount:
          returning an empty placeholder instead unmounted it, the effect never ran again, and every
          async screen ended up with a blank card and a data table under it. The empty state is painted
          over the canvas rather than replacing it, so a null read never costs the instance. */}
      <div className="lp-chart-canvas">
        <div
          ref={container}
          role="img"
          aria-label={props.ariaLabel}
          aria-hidden={empty}
          style={{ height, width: '100%' }}
        />
        {empty ? (
          <div className="lp-chart-empty">
            <Empty
              image={Empty.PRESENTED_IMAGE_SIMPLE}
              description={props.emptyText ?? t('common.empty')}
            />
          </div>
        ) : null}
      </div>
      {empty || props.data === undefined ? null : (
        <details
          className="lp-chart-data"
          onToggle={(event) => setDataOpen(event.currentTarget.open)}
        >
          <summary>{t('chart.dataTable')}</summary>
          {dataOpen ? (
            <Table<Record<string, unknown>>
              rowKey="_key"
              size="small"
              pagination={false}
              {...(props.data.columns === undefined ? {} : { columns: props.data.columns })}
              dataSource={props.data.rows.map((row, index) => ({ _key: index, ...row }))}
              scroll={{ x: 'max-content' }}
            />
          ) : null}
        </details>
      )}
    </figure>
  );
}
