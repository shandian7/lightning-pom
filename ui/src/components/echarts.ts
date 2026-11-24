import * as echarts from 'echarts/core';
import { BarChart, LineChart, PieChart } from 'echarts/charts';
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components';
import { CanvasRenderer } from 'echarts/renderers';
import { LabelLayout, LegacyGridContainLabel } from 'echarts/features';
import { themeTokens, type ThemeMode } from '../theme';

/**
 * The one place ECharts is registered, and only with the pieces the console uses. A full `import * as
 * echarts from 'echarts'` ships about a megabyte to first paint; this set - the three chart families the
 * console draws (line, bar, pie), the grid, tooltip and legend, the canvas renderer and label layout - is a
 * fraction of it and travels in its own chunk rather than the shell.
 *
 * <p>Registered on measured use, not on possibility: scatter, data-zoom and mark-line were registered here
 * and used nowhere, and together they were most of why the chart chunk grew past the 600 KB per-chunk
 * ceiling while the JS total looked fine. Add a family or component when a screen actually draws it; do not
 * import `echarts/*` from a screen.
 */
echarts.use([
  BarChart,
  LineChart,
  PieChart,
  GridComponent,
  LegendComponent,
  TooltipComponent,
  LabelLayout,
  // v6 turns grid.containLabel into an opt-in shim; every option here was written against the v5 reading,
  // where it reserves room for axis labels. Registering the shim keeps that reading instead of silently
  // letting long tick labels clip at the plot's edge.
  LegacyGridContainLabel,
  CanvasRenderer,
]);

export { echarts };

/** The option shape the wrapper takes; ECharts calls it {@code EChartsCoreOption} in v6. */
export type ChartOption = echarts.EChartsCoreOption;

/** The palette and ink the charts use, resolved from the same tokens as the rest of the console. */
export function chartTheme(mode: ThemeMode): {
  palette: string[];
  semantic: Record<'success' | 'warning' | 'error' | 'info', string>;
  ink: string;
  subtleInk: string;
  splitLine: string;
  tooltipBg: string;
} {
  const tokens = themeTokens(mode).token as Record<string, string | undefined> | undefined;
  const dark = mode === 'dark';
  return {
    // Slot map, on purpose: 1-3 are a single-hue mint ramp for non-semantic series (at most three,
    // extras fold into "other"); 4-6 are reserved for semantic series (success / warning / error)
    // and may only appear in a status chart; 7 is the zinc "other" bucket. A chart that cannot say
    // which slot a series belongs to must not eat the palette by index.
    palette: dark
      ? [
          '#34D399',
          'rgba(52,211,153,0.65)',
          'rgba(52,211,153,0.40)',
          '#95de64',
          '#ffc53d',
          '#ff7875',
          '#A1A1AA',
        ]
      : [
          '#047857',
          'rgba(4,120,87,0.65)',
          'rgba(4,120,87,0.40)',
          '#237804',
          '#874d00',
          '#cf1322',
          '#71717A',
        ],
    // The semantic slots as names, so a status chart pins a slice instead of counting palette indices.
    semantic: {
      success: dark ? '#95de64' : '#237804',
      warning: dark ? '#ffc53d' : '#874d00',
      error: dark ? '#ff7875' : '#cf1322',
      info: dark ? '#34D399' : '#047857',
    },
    ink: dark ? 'rgba(255, 255, 255, 0.85)' : 'rgba(0, 0, 0, 0.88)',
    subtleInk: tokens?.colorTextTertiary ?? (dark ? 'rgba(255,255,255,0.62)' : 'rgba(0,0,0,0.62)'),
    splitLine: dark ? 'rgba(255, 255, 255, 0.12)' : 'rgba(0, 0, 0, 0.08)',
    tooltipBg: tokens?.colorBgElevated ?? (dark ? '#1A1A1E' : '#ffffff'),
  };
}
