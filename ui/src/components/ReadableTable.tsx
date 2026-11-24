import { Table, type TableProps } from 'antd';
import type { ReactNode } from 'react';
import { useTablePreferences } from '../hooks/useTablePreferences';
import { TableToolbar, type ColumnOption } from './TableToolbar';
import { TableViewCards } from './TableViewCards';

/**
 * The one table shape every list screen uses: a read whose not-yet-arrived state, its empty answer and its
 * in-flight spinner are three hand-kept props that drifted apart screen by screen. Here the read is one value
 * - `null` is "not read yet" and renders `unreadText`, an empty array renders `emptyText`, anything else renders
 * as data - and `loading` is the in-flight flag the table overlays.
 *
 * <p>Every other table prop passes straight through. On top of that single shape it now carries the shared
 * table experience (F13): density, column visibility/order and a card view, all persisted per user and tenant.
 * The old three-state contract and every one of the 26 call sites stay unchanged - the toolbar simply sits
 * above the table with defaults that reproduce today's small, all-columns, table view. `tableUi={false}` opts a
 * small in-dialog table out of the toolbar without giving up the three-state contract.
 */

type Column = NonNullable<TableProps<object>['columns']>[number];

function columnId(column: Column, index: number): string {
  if ('children' in column) {
    return `group-${index}`;
  }
  if (column.key !== undefined && column.key !== null) {
    return String(column.key);
  }
  if (column.dataIndex !== undefined && column.dataIndex !== null) {
    return (Array.isArray(column.dataIndex) ? column.dataIndex : [column.dataIndex]).join('.');
  }
  return String(index);
}

function columnTitle(column: Column, index: number): string {
  if ('children' in column) {
    return `第 ${index + 1} 组`;
  }
  const title = column.title;
  if (typeof title === 'string' || typeof title === 'number') {
    return String(title);
  }
  return columnId(column, index);
}

export function ReadableTable<T extends object>(
  props: {
    reading: readonly T[] | null;
    loading?: boolean;
    unreadText?: ReactNode;
    emptyText: ReactNode;
    columns: TableProps<T>['columns'];
    /** Stable id for the persisted preferences; defaults to the declared column ids. */
    tableId?: string;
    /** Set false for a small table inside a dialog or drawer that needs no toolbar. */
    tableUi?: boolean;
    /** Right-hand slot in the toolbar, normally the pager: controls left, paging right, one row. */
    toolbarExtra?: ReactNode;
  } & Omit<TableProps<T>, 'columns' | 'dataSource' | 'locale' | 'loading'>,
) {
  const {
    reading,
    loading = false,
    unreadText,
    emptyText,
    columns,
    tableId,
    tableUi = true,
    toolbarExtra,
    ...rest
  } = props;
  const declared = (columns ?? []) as Column[];
  const ids = declared.map(columnId);
  const derivedId = tableId ?? ids.join('|');
  const { prefs, update, reset } = useTablePreferences(derivedId);

  // A caller's `size` used to win because rest was spread last; the density preference now wins instead, while
  // every other caller prop still passes through untouched.
  const { size: _ignoredSize, ...tableRest } = rest;
  const byId = new Map(declared.map((column, index) => [ids[index], column]));
  const order = prefs.order.length > 0 ? prefs.order.filter((id) => byId.has(id)) : ids;
  const visible = order.filter((id) => !prefs.hidden.includes(id));
  const effectiveIds = visible.length > 0 ? visible : ids; // never hide every column
  const effectiveColumns = effectiveIds.map((id) => byId.get(id)) as NonNullable<
    TableProps<T>['columns']
  >;

  const options: ColumnOption[] = declared.map((column, index) => ({
    id: ids[index] ?? columnId(column, index),
    title: columnTitle(column, index),
  }));

  const body =
    tableUi && prefs.view === 'cards' ? (
      <TableViewCards<T>
        reading={reading}
        unreadText={unreadText}
        emptyText={emptyText}
        columns={effectiveColumns}
        rowKey={rest.rowKey}
      />
    ) : (
      <Table<T>
        loading={loading}
        columns={effectiveColumns}
        dataSource={reading ?? []}
        locale={{
          emptyText: reading === null && unreadText !== undefined ? unreadText : emptyText,
        }}
        size={prefs.density}
        {...tableRest}
      />
    );

  if (!tableUi) {
    return body;
  }
  return (
    <>
      <TableToolbar
        columns={options}
        prefs={prefs}
        update={update}
        reset={reset}
        extra={toolbarExtra}
      />
      {body}
    </>
  );
}
