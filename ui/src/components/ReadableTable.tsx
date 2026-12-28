// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Grid, Table, type TableProps } from 'antd';
import { useMemo, type ReactNode } from 'react';
import { usePreferenceScope } from '../preferences/PreferenceScope';
import { hasStoredTablePreferences, useTablePreferences } from '../hooks/useTablePreferences';
import { t, type MessageKey } from '../i18n/i18n';
import { ListSkeleton } from './ListSkeleton';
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
 * The old three-state contract and existing call sites stay unchanged - the toolbar simply sits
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
    return t('common.table.group', { n: index + 1 });
  }
  const title = column.title;
  if (typeof title === 'string' || typeof title === 'number') {
    return String(title);
  }
  return columnId(column, index);
}

/** The settings popover's column list, shared so a card can host the same door in its own header. */
export function tableColumnOptions(columns: readonly Column[]): ColumnOption[] {
  return columns.map((column, index) => ({
    id: columnId(column, index),
    title: columnTitle(column, index),
  }));
}

export function ReadableTable<T extends object>(
  props: {
    reading: readonly T[] | null;
    loading?: boolean;
    unreadText?: ReactNode;
    emptyText: ReactNode;
    /**
     * Must be a stable reference - a module-level constant or a `useMemo`. Every derivation below
     * (declared/byId/order/visible/effectiveColumns) keys on this identity, so an array rebuilt per
     * render defeats the whole chain and hands antd a fresh table each poll tick.
     */
    columns: TableProps<T>['columns'];
    /** Stable id for the persisted preferences; defaults to the declared column ids. */
    tableId?: string;
    /** Set false for a small table inside a dialog or drawer that needs no toolbar. */
    tableUi?: boolean;
    /**
     * Whether the card view is part of this table's display preferences. Defaults to {@link tableUi}: a
     * toolbar offers the switch, a table without one stays a table. A card that parks the same settings
     * door in its own header passes `true` here while keeping `tableUi={false}` for the body.
     */
    cardView?: boolean;
    /** Right-hand slot in the toolbar, normally the pager: controls left, paging right, one row. */
    toolbarExtra?: ReactNode;
    /** Catalogue key naming the list for a screen reader; rendered as a visually hidden caption. */
    tableLabelKey?: MessageKey;
  } & Omit<TableProps<T>, 'columns' | 'dataSource' | 'locale' | 'loading' | 'rowSelection'> & {
      rowSelection?: TableProps<T>['rowSelection'];
    },
) {
  const {
    reading,
    loading = false,
    unreadText,
    emptyText,
    columns,
    tableId,
    tableUi = true,
    cardView = tableUi,
    toolbarExtra,
    tableLabelKey,
    ...rest
  } = props;
  const declared = useMemo(() => (columns ?? []) as Column[], [columns]);
  const ids = useMemo(() => declared.map(columnId), [declared]);
  // Every screen passes its own `tableId`: a derived one is a function of the column key set alone, so
  // two tables with the same shape shared one preference slot (density, view, hidden, order). The
  // fallback stays for `tableUi={false}` dialog tables and for tests that only exercise rendering.
  const derivedId = tableId ?? ids.join('|');
  const { prefs, update, reset } = useTablePreferences(derivedId);
  const scope = usePreferenceScope();
  const screens = Grid.useBreakpoint();
  // A first-time phone reader gets cards instead of a wide table; once the operator explicitly chooses,
  // that saved choice wins on every viewport. The automatic switch belongs to the toolbar: a table whose
  // settings are parked elsewhere keeps the operator's own view so that door and the body agree.
  const view =
    tableUi && screens.sm === false && !hasStoredTablePreferences(derivedId, scope)
      ? 'cards'
      : prefs.view;

  // A caller's `size` used to win because rest was spread last; the density preference now wins instead, while
  // every other caller prop still passes through untouched.
  const { size: _ignoredSize, rowSelection, ...tableRest } = rest;
  // The derivations below sit on every table's render path, including the ones a 5s poll re-renders. They are
  // keyed by the caller's column identity, so a caller that builds its columns per render still gets fresh
  // columns - only the polls, which pass the same array, reuse the previous answer.
  const byId = useMemo(
    () => new Map(declared.map((column, index) => [ids[index], column])),
    [declared, ids],
  );
  const order = useMemo(
    () => (prefs.order.length > 0 ? prefs.order.filter((id) => byId.has(id)) : ids),
    [prefs.order, byId, ids],
  );
  const visible = useMemo(
    () => order.filter((id) => !prefs.hidden.includes(id)),
    [order, prefs.hidden],
  );
  const effectiveIds = visible.length > 0 ? visible : ids; // never hide every column
  const effectiveColumns = useMemo(
    () => effectiveIds.map((id) => byId.get(id)) as NonNullable<TableProps<T>['columns']>,
    [effectiveIds, byId],
  );

  const options = useMemo<ColumnOption[]>(() => tableColumnOptions(declared), [declared]);

  // A first read in flight is neither an empty answer nor a spinner floating over one: the rows are on
  // their way. Six placeholder lines borrow the height of a real page so the arriving table does not jump
  // the screen, and no false "no data" shows under the spinner.
  const firstReadPending = reading === null && loading;

  const body =
    cardView && view === 'cards' ? (
      <TableViewCards<T>
        reading={reading}
        loading={loading}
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
        caption={
          tableLabelKey === undefined ? undefined : (
            <span className="lp-visually-hidden">{t(tableLabelKey)}</span>
          )
        }
        locale={{
          emptyText: reading === null && unreadText !== undefined ? unreadText : emptyText,
        }}
        size={prefs.density}
        {...(rowSelection === undefined ? {} : { rowSelection })}
        {...tableRest}
      />
    );

  if (!tableUi) {
    return firstReadPending ? <ListSkeleton /> : body;
  }
  return (
    <>
      <TableToolbar
        columns={options}
        prefs={{ ...prefs, view }}
        update={update}
        reset={reset}
        extra={toolbarExtra}
      />
      {firstReadPending ? <ListSkeleton /> : body}
    </>
  );
}
