// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Spin, type TableProps } from 'antd';
import type { ReactNode } from 'react';
import { t } from '../i18n/i18n';

/** The card view of a list table (F13): the same columns, read as labelled rows on one card per record. */
export function TableViewCards<T extends object>(props: {
  reading: readonly T[] | null;
  loading?: boolean;
  unreadText?: ReactNode;
  emptyText: ReactNode;
  columns: NonNullable<TableProps<T>['columns']>;
  rowKey?: TableProps<T>['rowKey'];
}) {
  const { reading, loading = false, unreadText, emptyText, columns, rowKey } = props;
  if (reading === null) {
    return <div className="lp-table-cards-state">{unreadText ?? t('app.loadingScreen')}</div>;
  }
  if (reading.length === 0) {
    return <div className="lp-table-cards-state">{emptyText}</div>;
  }

  const cellValue = (record: T, dataIndex: unknown): unknown => {
    if (dataIndex === undefined || dataIndex === null) {
      return undefined;
    }
    const path = Array.isArray(dataIndex) ? dataIndex : [dataIndex];
    let value: unknown = record;
    for (const segment of path) {
      if (value === null || value === undefined || typeof value !== 'object') {
        return undefined;
      }
      value = (value as Record<string, unknown>)[String(segment)];
    }
    return value;
  };

  const keyOf = (record: T, index: number): string | number => {
    if (typeof rowKey === 'function') {
      return String(rowKey(record, index));
    }
    if (typeof rowKey === 'string') {
      const value = (record as Record<string, unknown>)[rowKey];
      return value === undefined || value === null ? index : String(value);
    }
    return index;
  };

  return (
    // The cards are what a refresh is refreshing, so the overlay belongs on them rather than nowhere: a
    // polling re-read used to swap the rows under the operator with no sign a read was in flight at all.
    <Spin spinning={loading}>
      <ul className="lp-table-cards">
        {reading.map((record, index) => (
          <li className="lp-table-card" key={keyOf(record, index)}>
            {columns.map((column, columnIndex) => {
              if (!column || 'children' in column) {
                return null;
              }
              const rawTitle = column.title;
              const label: ReactNode =
                typeof rawTitle === 'function'
                  ? (column.key ?? String(column.dataIndex ?? ''))
                  : (rawTitle as ReactNode);
              const raw = cellValue(record, column.dataIndex);
              const rendered = column.render ? column.render(raw, record, index) : raw;
              const shown: ReactNode =
                typeof rendered === 'string' || typeof rendered === 'number'
                  ? rendered
                  : ((rendered ?? '—') as ReactNode);
              return (
                <div
                  className="lp-table-card-row"
                  key={column.key ?? String(column.dataIndex) ?? columnIndex}
                >
                  <span className="lp-table-card-label">{label}</span>
                  <span className="lp-table-card-value">{shown}</span>
                </div>
              );
            })}
          </li>
        ))}
      </ul>
    </Spin>
  );
}
