// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useEffect, useState } from 'react';
import { Empty, Modal, Space, Table, Tag, Typography } from 'antd';
import {
  isFailure,
  listMonitorChecks,
  listMonitorNotifications,
  type AlertChannelView,
  type MonitorCheckView,
  type MonitorItemView,
  type MonitorNotificationView,
} from '../../api/api';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';
import { CheckTrend } from './CheckTrend';
import { sendStatusTone, statusLabel, statusTone } from './monitorModel';

/** One item's check history with its trend, and the notifications those checks produced. */
export function MonitorHistoryModal(props: {
  item: MonitorItemView | null;
  channels: AlertChannelView[];
  onClose: () => void;
}) {
  const [checks, setChecks] = useState<MonitorCheckView[] | null>(null);
  const [notifications, setNotifications] = useState<MonitorNotificationView[] | null>(null);
  const { item } = props;

  useEffect(() => {
    if (!item) {
      setChecks(null);
      setNotifications(null);
      return;
    }
    let live = true;
    setChecks(null);
    setNotifications(null);
    void Promise.all([listMonitorChecks(item.id), listMonitorNotifications(item.id)]).then(
      ([checksResult, notificationsResult]) => {
        if (!live) {
          return;
        }
        setChecks(isFailure(checksResult) ? [] : checksResult);
        setNotifications(isFailure(notificationsResult) ? [] : notificationsResult);
      },
    );
    return () => {
      live = false;
    };
  }, [item]);

  const channelName = (id: string) =>
    props.channels.find((channel) => channel.id === id)?.name ?? id;

  return (
    <Modal
      open={item !== null}
      title={item ? t('alerts.monitor.history.title', { name: item.name }) : ''}
      onCancel={props.onClose}
      footer={null}
      width={760}
      destroyOnHidden
    >
      {item ? (
        <Space orientation="vertical" size={16} style={{ width: '100%' }}>
          <CheckTrend checks={checks ?? []} />
          <Table<MonitorCheckView>
            rowKey="id"
            size="small"
            loading={checks === null}
            dataSource={checks ?? []}
            pagination={false}
            scroll={{ y: 220 }}
            columns={[
              {
                title: t('alerts.monitor.history.col.time'),
                key: 'time',
                width: 170,
                render: (_: unknown, row: MonitorCheckView) => when(row.checkedAtEpochMillis),
              },
              {
                title: t('alerts.monitor.col.status'),
                key: 'status',
                width: 90,
                render: (_: unknown, row: MonitorCheckView) => (
                  <Tag color={statusTone(row.status)}>{statusLabel(row.status)}</Tag>
                ),
              },
              {
                title: t('alerts.monitor.history.col.value'),
                key: 'value',
                width: 90,
                render: (_: unknown, row: MonitorCheckView) =>
                  row.value === null ? '—' : row.value.toFixed(1),
              },
              {
                title: t('alerts.monitor.history.col.message'),
                key: 'message',
                render: (_: unknown, row: MonitorCheckView) => row.message ?? '—',
              },
            ]}
          />
          <Typography.Title level={5}>{t('alerts.monitor.history.notifications')}</Typography.Title>
          <Table<MonitorNotificationView>
            rowKey="id"
            size="small"
            dataSource={notifications ?? []}
            pagination={false}
            scroll={{ y: 180 }}
            locale={{
              emptyText: (
                <Empty
                  image={Empty.PRESENTED_IMAGE_SIMPLE}
                  description={t('alerts.monitor.history.noNotifications')}
                />
              ),
            }}
            columns={[
              {
                title: t('alerts.monitor.history.col.time'),
                key: 'time',
                width: 170,
                render: (_: unknown, row: MonitorNotificationView) =>
                  when(row.createdAtEpochMillis),
              },
              {
                title: t('alerts.monitor.history.col.kind'),
                key: 'kind',
                width: 110,
                render: (_: unknown, row: MonitorNotificationView) => (
                  <Tag color={row.kind === 'DOWN' ? 'error' : 'success'}>
                    {t(`alerts.monitor.notify.${row.kind}`)}
                  </Tag>
                ),
              },
              {
                title: t('alerts.monitor.history.col.channel'),
                key: 'channel',
                width: 150,
                ellipsis: true,
                render: (_: unknown, row: MonitorNotificationView) => channelName(row.channelId),
              },
              {
                title: t('alerts.monitor.history.col.sendStatus'),
                key: 'status',
                width: 110,
                render: (_: unknown, row: MonitorNotificationView) => (
                  <Tag color={sendStatusTone(row.status)}>
                    {t(`alerts.monitor.sendStatus.${row.status}`)}
                  </Tag>
                ),
              },
              {
                title: t('alerts.monitor.history.col.error'),
                key: 'error',
                render: (_: unknown, row: MonitorNotificationView) => row.lastError ?? '—',
              },
            ]}
          />
        </Space>
      ) : null}
    </Modal>
  );
}
