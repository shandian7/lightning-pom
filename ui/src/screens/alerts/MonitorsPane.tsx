// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useMemo, useState } from 'react';
import { App, Alert, Button, Space, Switch, Tag, Typography } from 'antd';
import {
  deleteMonitorItem,
  isFailure,
  listAlertChannels,
  listMonitorItems,
  updateMonitorItem,
  type AlertChannelView,
  type Failure,
  type MonitorItemView,
} from '../../api/api';
import { ReadableTable } from '../../components/ReadableTable';
import { resolve, t } from '../../i18n/i18n';
import { when } from '../../utils/time';
import { MonitorEditorModal } from './MonitorEditorModal';
import { MonitorHistoryModal } from './MonitorHistoryModal';
import { kindLabel, statusLabel, statusTone } from './monitorModel';

/**
 * The monitor tab: the item list with enable switches, the create/edit dialog and the history dialog.
 * Each dialog owns its own reads and writes; this component owns only the list and which dialog is open.
 */
export function MonitorsPane() {
  const { message, modal } = App.useApp();
  const [items, setItems] = useState<MonitorItemView[] | null>(null);
  const [channels, setChannels] = useState<AlertChannelView[]>([]);
  const [failure, setFailure] = useState<Failure | null>(null);
  const [editor, setEditor] = useState<{ open: boolean; editing: MonitorItemView | null }>({
    open: false,
    editing: null,
  });
  const [historyItem, setHistoryItem] = useState<MonitorItemView | null>(null);

  const load = useCallback(async () => {
    const [itemsResult, channelsResult] = await Promise.all([
      listMonitorItems(),
      listAlertChannels(1, 200),
    ]);
    if (isFailure(itemsResult)) {
      setFailure(itemsResult);
    } else {
      setFailure(null);
      setItems(itemsResult);
    }
    if (!isFailure(channelsResult)) {
      setChannels(channelsResult.records);
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  const toggleEnabled = useCallback(
    async (row: MonitorItemView, enabled: boolean) => {
      const result = await updateMonitorItem(row.id, {
        name: row.name,
        kind: row.spec.kind,
        target: row.spec.target,
        metric: row.spec.metric,
        threshold: row.spec.threshold,
        intervalMinutes: row.spec.intervalMinutes,
        repeatMinutes: row.spec.repeatMinutes,
        enabled,
        channelIds: row.channelIds,
      });
      if (isFailure(result)) {
        message.error(resolve(result.message));
        return;
      }
      await load();
    },
    [load, message],
  );

  const remove = useCallback(
    (row: MonitorItemView) => {
      modal.confirm({
        title: t('alerts.monitor.delete.title', { name: row.name }),
        content: t('alerts.monitor.delete.body'),
        okText: t('common.delete'),
        okButtonProps: { danger: true },
        cancelText: t('common.cancel'),
        onOk: async () => {
          const result = await deleteMonitorItem(row.id);
          if (isFailure(result)) {
            message.error(resolve(result.message));
            return;
          }
          await load();
        },
      });
    },
    [load, message, modal],
  );

  const openCreate = useCallback(() => setEditor({ open: true, editing: null }), []);

  const columns = useMemo(
    () => [
      {
        title: t('alerts.monitor.col.name'),
        dataIndex: 'name',
        key: 'name',
        width: 160,
        ellipsis: true,
      },
      {
        title: t('alerts.monitor.col.kind'),
        key: 'kind',
        width: 130,
        render: (_: unknown, row: MonitorItemView) => <Tag>{kindLabel(row.spec.kind)}</Tag>,
      },
      {
        title: t('alerts.monitor.col.target'),
        key: 'target',
        width: 220,
        ellipsis: true,
        render: (_: unknown, row: MonitorItemView) => (
          <Typography.Text code>{row.spec.target}</Typography.Text>
        ),
      },
      {
        title: t('alerts.monitor.col.status'),
        key: 'status',
        width: 100,
        render: (_: unknown, row: MonitorItemView) => (
          <Tag color={statusTone(row.state.status)}>{statusLabel(row.state.status)}</Tag>
        ),
      },
      {
        title: t('alerts.monitor.col.interval'),
        key: 'interval',
        width: 110,
        render: (_: unknown, row: MonitorItemView) =>
          t('alerts.monitor.minutes', { count: row.spec.intervalMinutes }),
      },
      {
        title: t('alerts.monitor.col.last'),
        key: 'last',
        width: 240,
        render: (_: unknown, row: MonitorItemView) => (
          <Space orientation="vertical" size={0}>
            <Typography.Text>{row.state.lastDetail ?? '—'}</Typography.Text>
            <Typography.Text type="secondary">
              {row.state.lastCheckedAtEpochMillis
                ? when(row.state.lastCheckedAtEpochMillis)
                : t('alerts.monitor.never')}
            </Typography.Text>
          </Space>
        ),
      },
      {
        title: t('alerts.monitor.col.enabled'),
        key: 'enabled',
        width: 90,
        render: (_: unknown, row: MonitorItemView) => (
          <Switch
            size="small"
            checked={row.enabled}
            onChange={(checked) => void toggleEnabled(row, checked)}
          />
        ),
      },
      {
        title: t('alerts.monitor.col.actions'),
        key: 'actions',
        width: 220,
        render: (_: unknown, row: MonitorItemView) => (
          <Space size={4}>
            <Button
              size="small"
              type="link"
              onClick={() => setEditor({ open: true, editing: row })}
            >
              {t('common.edit')}
            </Button>
            <Button size="small" type="link" onClick={() => setHistoryItem(row)}>
              {t('alerts.monitor.action.history')}
            </Button>
            <Button size="small" type="link" danger onClick={() => remove(row)}>
              {t('common.delete')}
            </Button>
          </Space>
        ),
      },
    ],
    [remove, toggleEnabled],
  );

  return (
    <Space orientation="vertical" size={12} style={{ width: '100%' }}>
      <Space wrap>
        <Button type="primary" onClick={openCreate}>
          {t('alerts.monitor.action.create')}
        </Button>
        <Button onClick={() => void load()}>{t('common.refresh')}</Button>
        <Typography.Text type="secondary">{t('alerts.monitor.explainer')}</Typography.Text>
      </Space>
      {failure ? <Alert type="error" showIcon title={resolve(failure.message)} /> : null}
      <ReadableTable<MonitorItemView>
        tableId="alerts-monitors"
        rowKey="id"
        size="small"
        loading={items === null}
        reading={items}
        emptyText={t('alerts.monitor.empty')}
        columns={columns}
        pagination={false}
        scroll={{ x: 1200 }}
      />
      <MonitorEditorModal
        open={editor.open}
        editing={editor.editing}
        channels={channels}
        onCancel={() => setEditor({ open: false, editing: null })}
        onSaved={() => {
          setEditor({ open: false, editing: null });
          message.success(t('alerts.monitor.saved'));
          void load();
        }}
      />
      <MonitorHistoryModal
        item={historyItem}
        channels={channels}
        onClose={() => setHistoryItem(null)}
      />
    </Space>
  );
}
