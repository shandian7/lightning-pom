// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import type { TableProps } from 'antd';
import { resetTablePreferencesCache } from '../hooks/useTablePreferences';
import { PreferenceScopeProvider } from '../preferences/PreferenceScope';
import { ReadableTable } from './ReadableTable';

type Row = { name: string };

const columns: TableProps<Row>['columns'] = [{ title: '名称', dataIndex: 'name', key: 'name' }];

beforeEach(() => {
  localStorage.clear();
  resetTablePreferencesCache();
});
afterEach(cleanup);

describe('a readable table', () => {
  it('shows the unread sentence before the read lands', () => {
    render(
      <ReadableTable<Row>
        reading={null}
        loading={false}
        unreadText="正在读取…"
        emptyText="没有数据"
        columns={columns}
      />,
    );
    expect(screen.getByText('正在读取…')).toBeTruthy();
  });

  it('shows the empty sentence for an empty answer', () => {
    render(
      <ReadableTable<Row> reading={[]} loading={false} emptyText="没有数据" columns={columns} />,
    );
    expect(screen.getByText('没有数据')).toBeTruthy();
  });

  it('shows the rows once the read lands', () => {
    render(
      <ReadableTable<Row>
        rowKey="name"
        reading={[{ name: 'agent-1' }]}
        loading={false}
        emptyText="没有数据"
        columns={columns}
      />,
    );
    expect(screen.getByText('agent-1')).toBeTruthy();
    expect(screen.queryByText('没有数据')).toBeNull();
  });

  it('draws a skeleton for a first read in flight, never a false empty state', () => {
    render(
      <ReadableTable<Row>
        reading={null}
        loading
        unreadText="正在读取…"
        emptyText="没有数据"
        columns={columns}
      />,
    );
    expect(document.querySelector('.ant-skeleton')).not.toBeNull();
    expect(screen.queryByText('没有数据')).toBeNull();
  });

  it('overlays its in-flight flag on the rows already on screen', () => {
    render(
      <ReadableTable<Row>
        rowKey="name"
        reading={[{ name: 'agent-1' }]}
        loading
        emptyText="没有数据"
        columns={columns}
      />,
    );
    expect(document.querySelector('.ant-spin-spinning')).not.toBeNull();
  });
});

type TwoCol = { name: string; version: string };
const twoColumns: TableProps<TwoCol>['columns'] = [
  { title: '名称', dataIndex: 'name', key: 'name' },
  { title: '版本', dataIndex: 'version', key: 'version' },
];
const twoRows: TwoCol[] = [{ name: 'agent-1', version: '1.2.3' }];

function renderTable(ui = true) {
  return render(
    <PreferenceScopeProvider value={{ userId: 'u-1', tenant: 't-1' }}>
      <ReadableTable<TwoCol>
        rowKey="name"
        reading={twoRows}
        emptyText="没有数据"
        columns={twoColumns}
        tableId="test-table"
        tableUi={ui}
      />
    </PreferenceScopeProvider>,
  );
}

describe('the shared table experience', () => {
  it('keeps density, view and columns behind one display button', async () => {
    const user = userEvent.setup();
    renderTable();
    expect(screen.getByText('显示设置')).toBeTruthy();
    await user.click(screen.getByText('显示设置'));
    expect(screen.getByText('紧凑')).toBeTruthy(); // density options
    expect(screen.getByText('列设置')).toBeTruthy();
    expect(document.querySelector('table')).not.toBeNull();
  });

  it('switches to the card view and back', async () => {
    const user = userEvent.setup();
    renderTable();
    await user.click(screen.getByText('显示设置'));
    await user.click(screen.getByText('卡片'));
    expect(document.querySelector('.lp-table-cards')).not.toBeNull();
    expect(screen.getByRole('list')).toBeTruthy();
    expect(screen.getAllByRole('listitem')).toHaveLength(1);
    expect(screen.getByText('agent-1')).toBeTruthy();
    await user.click(screen.getByText('表格'));
    expect(document.querySelector('table')).not.toBeNull();
  });

  it('honours an explicit table preference on a first phone visit and persists the choice', () => {
    window.matchMedia = ((query: string) => ({
      matches: !query.includes('min-width: 768px'),
      media: query,
      onchange: null,
      addListener: () => {},
      removeListener: () => {},
      addEventListener: () => {},
      removeEventListener: () => {},
      dispatchEvent: () => false,
    })) as typeof window.matchMedia;
    localStorage.setItem(
      'lightningpom.table.prefs.t-1.u-1.test-table',
      JSON.stringify({ density: 'small', view: 'table', hidden: [], order: [] }),
    );
    renderTable();
    expect(document.querySelector('table')).not.toBeNull();
    expect(document.querySelector('.lp-table-cards')).toBeNull();
  });

  it('lets the toolbar be turned off for a small table', () => {
    renderTable(false);
    expect(screen.queryByText('显示设置')).toBeNull();
    expect(screen.getByText('agent-1')).toBeTruthy();
  });

  it('changes density through the toolbar and persists it scoped', async () => {
    const user = userEvent.setup();
    renderTable();
    await user.click(screen.getByText('显示设置'));
    await user.click(screen.getByText('宽松'));
    const stored = JSON.parse(
      localStorage.getItem('lightningpom.table.prefs.t-1.u-1.test-table') ?? '{}',
    );
    expect(stored.density).toBe('large');
  });

  it('shows the in-flight flag in the card view too', async () => {
    const user = userEvent.setup();
    render(
      <PreferenceScopeProvider value={{ userId: 'u-1', tenant: 't-1' }}>
        <ReadableTable<TwoCol>
          rowKey="name"
          reading={twoRows}
          loading
          emptyText="没有数据"
          columns={twoColumns}
          tableId="test-table-loading"
        />
      </PreferenceScopeProvider>,
    );
    await user.click(screen.getByText('显示设置'));
    await user.click(screen.getByText('卡片'));
    expect(document.querySelector('.lp-table-cards')).not.toBeNull();
    expect(document.querySelector('.ant-spin-spinning')).not.toBeNull();
  });

  it('refuses to hide the last visible column instead of silently showing them all again', async () => {
    const user = userEvent.setup();
    renderTable();
    await user.click(screen.getByText('显示设置'));

    const name = screen.getByRole('checkbox', { name: '名称' }) as HTMLInputElement;
    const version = screen.getByRole('checkbox', { name: '版本' }) as HTMLInputElement;
    await user.click(version);

    expect(version.checked).toBe(false);
    expect(name.disabled).toBe(true);
    const headers = Array.from(document.querySelectorAll('.ant-table-thead th')).map(
      (cell) => cell.textContent,
    );
    expect(headers).toEqual(['名称']);
  });
});
