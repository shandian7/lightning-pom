// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import {
  AppstoreOutlined,
  ArrowDownOutlined,
  ArrowUpOutlined,
  ColumnHeightOutlined,
  SettingOutlined,
  TableOutlined,
} from '@ant-design/icons';
import { Button, Checkbox, Popover, Segmented, Space, Tooltip, Typography } from 'antd';
import type { ReactNode } from 'react';
import { t } from '../i18n/i18n';
import type { TableDensity, TablePreferences, TableView } from '../hooks/useTablePreferences';

/**
 * The shared table toolbar (F13): density, view switch and column settings. Kept out of ReadableTable so the
 * three-state table stays readable; all state lives in TablePreferences, so the toolbar is controlled and its
 * choices are persisted by the caller. Column reorder uses explicit up/down buttons rather than drag events:
 * it is keyboard reachable, trivial to assert in jsdom, and the same id list drives both the checkbox order
 * and the rendered columns.
 */
export type ColumnOption = { id: string; title: string };

/**
 * The "显示设置" door on its own: the same density / view / column popover the toolbar carries, so a card
 * can park it in its header (and drop the grey toolbar row) without giving up any of the preferences.
 */
export function TableSettingsButton(props: {
  columns: ColumnOption[];
  prefs: TablePreferences;
  update: (patch: Partial<TablePreferences>) => void;
  reset: () => void;
}) {
  const { columns, prefs, update, reset } = props;
  const setDensity = (value: string | number) => update({ density: value as TableDensity });
  const setView = (value: string | number) => update({ view: value as TableView });

  // Preferences written before this guard existed can name every column as hidden. The table reads such a
  // preference as "show all", so the checkboxes must read it the same way or the popover contradicts the
  // render: everything unchecked while every column is on screen.
  const hidden = prefs.hidden.filter((id) => columns.some((column) => column.id === id));
  const effectiveHidden = hidden.length >= columns.length ? [] : hidden;

  const toggleColumn = (id: string, checked: boolean) => {
    if (checked) {
      update({ hidden: effectiveHidden.filter((entry) => entry !== id) });
      return;
    }
    // The last visible column is not a preference, it is the table: hiding it would leave nothing to read,
    // so the checkbox says no instead of letting the render silently contradict the popover.
    if (effectiveHidden.length >= columns.length - 1) {
      return;
    }
    update({ hidden: [...effectiveHidden, id] });
  };

  const move = (id: string, delta: -1 | 1) => {
    const current = prefs.order.length > 0 ? prefs.order : columns.map((column) => column.id);
    const from = current.indexOf(id);
    const to = from + delta;
    if (from < 0 || to < 0 || to >= current.length) {
      return;
    }
    const next = [...current];
    const a = next[from] as string;
    const b = next[to] as string;
    next[from] = b;
    next[to] = a;
    update({ order: next });
  };

  const settings = (
    <Space orientation="vertical" size={8} className="lp-table-column-settings">
      {columns.map((column) => {
        const index = (
          prefs.order.length > 0 ? prefs.order : columns.map((item) => item.id)
        ).indexOf(column.id);
        const isLastVisible =
          !effectiveHidden.includes(column.id) && effectiveHidden.length >= columns.length - 1;
        return (
          <Space key={column.id} size={4} wrap>
            <Tooltip title={isLastVisible ? t('common.table.columns.keepOne') : undefined}>
              <Checkbox
                checked={!effectiveHidden.includes(column.id)}
                disabled={isLastVisible}
                onChange={(event) => toggleColumn(column.id, event.target.checked)}
              >
                {column.title}
              </Checkbox>
            </Tooltip>
            <Tooltip title={t('common.table.moveUp')}>
              <Button
                type="text"
                size="small"
                aria-label={`${t('common.table.moveUp')}: ${column.title}`}
                icon={<ArrowUpOutlined />}
                disabled={index <= 0}
                onClick={() => move(column.id, -1)}
              />
            </Tooltip>
            <Tooltip title={t('common.table.moveDown')}>
              <Button
                type="text"
                size="small"
                aria-label={`${t('common.table.moveDown')}: ${column.title}`}
                icon={<ArrowDownOutlined />}
                disabled={index < 0 || index >= columns.length - 1}
                onClick={() => move(column.id, 1)}
              />
            </Tooltip>
          </Space>
        );
      })}
      <Button type="link" size="small" onClick={reset}>
        {t('common.table.columns.reset')}
      </Button>
    </Space>
  );

  const display = (
    <Space orientation="vertical" size={12} className="lp-table-display-settings">
      <Space orientation="vertical" size={4}>
        <Typography.Text type="secondary">{t('common.table.density')}</Typography.Text>
        <Segmented
          aria-label={t('common.table.density')}
          value={prefs.density}
          onChange={setDensity}
          options={[
            {
              value: 'small',
              icon: <ColumnHeightOutlined />,
              label: t('common.table.density.small'),
            },
            { value: 'medium', label: t('common.table.density.medium') },
            { value: 'large', label: t('common.table.density.large') },
          ]}
        />
      </Space>
      <Space orientation="vertical" size={4}>
        <Typography.Text type="secondary">{t('common.table.view')}</Typography.Text>
        <Segmented
          aria-label={t('common.table.view')}
          value={prefs.view}
          onChange={setView}
          options={[
            { value: 'table', icon: <TableOutlined />, label: t('common.table.view.table') },
            { value: 'cards', icon: <AppstoreOutlined />, label: t('common.table.view.cards') },
          ]}
        />
      </Space>
      <div>
        <Typography.Text type="secondary">{t('common.table.columns')}</Typography.Text>
        {settings}
      </div>
    </Space>
  );

  return (
    <Popover content={display} title={t('common.table.display')} trigger="click">
      <Button
        type="text"
        size="small"
        icon={<SettingOutlined />}
        aria-label={t('common.table.display')}
      >
        {t('common.table.display')}
      </Button>
    </Popover>
  );
}

export function TableToolbar(props: {
  columns: ColumnOption[];
  prefs: TablePreferences;
  update: (patch: Partial<TablePreferences>) => void;
  reset: () => void;
  /** Right-hand slot, normally the pager: display controls on the left, paging on the right, one row. */
  extra?: ReactNode;
}) {
  return (
    <div className="lp-table-toolbar">
      <TableSettingsButton
        columns={props.columns}
        prefs={props.prefs}
        update={props.update}
        reset={props.reset}
      />
      {props.extra === undefined ? null : (
        <div className="lp-table-toolbar-extra">{props.extra}</div>
      )}
    </div>
  );
}
