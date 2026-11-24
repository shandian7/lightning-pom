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

  it('overlays its in-flight flag', () => {
    render(
      <ReadableTable<Row>
        reading={null}
        loading
        unreadText="正在读取…"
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
  it('shows the toolbar with the table view by default', () => {
    renderTable();
    expect(screen.getByText('紧凑')).toBeTruthy(); // density options
    expect(screen.getByText('列设置')).toBeTruthy();
    expect(document.querySelector('table')).not.toBeNull();
  });

  it('switches to the card view and back', async () => {
    const user = userEvent.setup();
    renderTable();
    await user.click(screen.getByText('卡片'));
    expect(document.querySelector('.lp-table-cards')).not.toBeNull();
    expect(screen.getByText('agent-1')).toBeTruthy();
    await user.click(screen.getByText('表格'));
    expect(document.querySelector('table')).not.toBeNull();
  });

  it('lets the toolbar be turned off for a small table', () => {
    renderTable(false);
    expect(screen.queryByText('列设置')).toBeNull();
    expect(screen.getByText('agent-1')).toBeTruthy();
  });

  it('changes density through the toolbar and persists it scoped', async () => {
    const user = userEvent.setup();
    renderTable();
    await user.click(screen.getByText('宽松'));
    const stored = JSON.parse(
      localStorage.getItem('lightningpom.table.prefs.t-1.u-1.test-table') ?? '{}',
    );
    expect(stored.density).toBe('large');
  });
});
