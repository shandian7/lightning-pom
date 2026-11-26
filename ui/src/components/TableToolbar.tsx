import {
  AppstoreOutlined,
  ArrowDownOutlined,
  ArrowUpOutlined,
  ColumnHeightOutlined,
  SettingOutlined,
  TableOutlined,
} from '@ant-design/icons';
import { Button, Checkbox, Popover, Segmented, Space, Tooltip } from 'antd';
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

export function TableToolbar(props: {
  columns: ColumnOption[];
  prefs: TablePreferences;
  update: (patch: Partial<TablePreferences>) => void;
  reset: () => void;
  /** Right-hand slot, normally the pager: display controls on the left, paging on the right, one row. */
  extra?: ReactNode;
}) {
  const { columns, prefs, update, reset, extra } = props;
  const setDensity = (value: string | number) => update({ density: value as TableDensity });
  const setView = (value: string | number) => update({ view: value as TableView });

  const toggleColumn = (id: string, checked: boolean) => {
    const hidden = checked ? prefs.hidden.filter((entry) => entry !== id) : [...prefs.hidden, id];
    update({ hidden });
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
        return (
          <Space key={column.id} size={4} wrap>
            <Checkbox
              checked={!prefs.hidden.includes(column.id)}
              onChange={(event) => toggleColumn(column.id, event.target.checked)}
            >
              {column.title}
            </Checkbox>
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

  return (
    <div
      className="lp-table-toolbar"
      style={{
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'space-between',
        flexWrap: 'wrap',
        gap: 8,
        marginBottom: 8,
      }}
    >
      <Space size={8} wrap>
        <Tooltip title={t('common.table.density')}>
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
        </Tooltip>
        <Segmented
          aria-label={t('common.table.view')}
          value={prefs.view}
          onChange={setView}
          options={[
            { value: 'table', icon: <TableOutlined />, label: t('common.table.view.table') },
            { value: 'cards', icon: <AppstoreOutlined />, label: t('common.table.view.cards') },
          ]}
        />
        <Popover content={settings} title={t('common.table.columns')} trigger="click">
          <Button
            type="text"
            size="small"
            icon={<SettingOutlined />}
            aria-label={t('common.table.columns')}
          >
            {t('common.table.columns')}
          </Button>
        </Popover>
      </Space>
      {extra === undefined ? null : <div style={{ flexShrink: 0 }}>{extra}</div>}
    </div>
  );
}
