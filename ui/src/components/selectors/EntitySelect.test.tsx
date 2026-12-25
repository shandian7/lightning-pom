// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Page } from '../../api/core';
import { EntitySelect, type EntityOption } from './EntitySelect';

const option = (value: string, label: string, secondary?: string): EntityOption => ({
  value,
  label,
  secondary,
});

function page(records: EntityOption[]): Page<EntityOption> {
  return { records, total: records.length, size: 20, current: 1, pages: 1 };
}

afterEach(cleanup);

describe('EntitySelect', () => {
  it('shows the initial option label while editing an entity outside the first page', async () => {
    const fetch = vi.fn(async () => page([option('a2', 'another-machine')]));
    render(
      <EntitySelect
        value="a1"
        onChange={() => {}}
        fetch={fetch}
        placeholder="machine"
        ariaLabel="machine"
        initialOptions={[option('a1', 'current-machine')]}
      />,
    );
    expect(await screen.findByText('current-machine')).toBeTruthy();
    expect(screen.queryByText('a1')).toBeNull();
  });

  it('debounces a search into the query parameter and emits the id', async () => {
    const fetch = vi.fn(async () => page([option('a1', 'db-prod', '10.0.0.1')]));
    const onChange = vi.fn();
    render(
      <EntitySelect onChange={onChange} fetch={fetch} placeholder="machine" ariaLabel="machine" />,
    );

    const combobox = screen.getByRole('combobox', { name: 'machine' });
    fireEvent.mouseDown(combobox.closest('.ant-select-selector') ?? combobox);
    fireEvent.change(combobox, { target: { value: 'db' } });

    await waitFor(() => expect(fetch).toHaveBeenLastCalledWith('db', 1, 20), { timeout: 2_000 });
    fireEvent.click(await screen.findByText('db-prod'));
    expect(onChange).toHaveBeenCalledWith('a1');
  });
});
