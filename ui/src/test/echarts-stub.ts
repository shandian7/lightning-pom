// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * An inert stand-in for ECharts, swapped in for the unit tests (see `vitest.config.ts`).
 *
 * <p>ECharts draws on a real canvas inside a laid-out DOM. jsdom has neither: `getContext('2d')` is the
 * measure-text stub below and every element reports a zero client box, so a real `echarts.init` throws
 * "Can't get DOM width or height" - and the throw happens in an effect, which takes the screen's error
 * boundary down with it. The unit tests assert what a chart says (its accessible label and the same
 * numbers as a data table), never how it paints, so the library is replaced wholesale rather than
 * half-emulated.
 *
 * <p>Keep the exports in step with `src/components/echarts.ts`, the one place the console imports ECharts.
 */

type Stub = Record<string, unknown>;

const noop = (): void => {};

export function use(): void {}

export function init(): Stub {
  return {
    setOption: noop,
    clear: noop,
    resize: noop,
    dispose: noop,
    on: noop,
    off: noop,
    getOption: () => ({}),
  };
}

// Referenced only as a type by `Chart.tsx`; a class keeps the same shape as the real export.
export class ECharts {}

export const BarChart: Stub = {};
export const LineChart: Stub = {};
export const PieChart: Stub = {};
export const GridComponent: Stub = {};
export const LegendComponent: Stub = {};
export const TooltipComponent: Stub = {};
export const CanvasRenderer: Stub = {};
export const LabelLayout: Stub = {};
export const LegacyGridContainLabel: Stub = {};
