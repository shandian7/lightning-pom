// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { Chart } from './Chart';

const OPTION = { series: [{ type: 'bar', data: [1, 2, 3] }] };

afterEach(cleanup);

/**
 * The holder ECharts initialises into must exist on the very first render, because the mount effect runs
 * exactly once and never retries. An earlier version returned an empty placeholder instead of the holder
 * whenever the first read had not landed yet, which left every async screen with a blank card and a data
 * table under it - the canvas was never initialised at all.
 */
describe('Chart', () => {
  it('keeps the canvas holder mounted while the first read is empty, then fills it when data lands', () => {
    const { container, rerender } = render(
      <Chart
        option={null}
        ariaLabel="fleet distribution"
        height={120}
        emptyText="no reading yet"
      />,
    );
    const holder = container.querySelector('div[role="img"]');
    expect(holder).not.toBeNull();
    expect(screen.getByText('no reading yet')).toBeTruthy();
    expect(container.querySelector('details.lp-chart-data')).toBeNull();

    rerender(
      <Chart
        option={OPTION}
        ariaLabel="fleet distribution"
        height={120}
        data={{ columns: [{ title: 'label', dataIndex: 'label' }], rows: [{ label: 'a' }] }}
      />,
    );

    // The same node, still connected: the instance the mount effect created is the one now drawing.
    expect(container.querySelector('div[role="img"]')).toBe(holder);
    expect(holder?.isConnected).toBe(true);
    expect(screen.queryByText('no reading yet')).toBeNull();
    expect(container.querySelector('details.lp-chart-data')).not.toBeNull();
  });
});
