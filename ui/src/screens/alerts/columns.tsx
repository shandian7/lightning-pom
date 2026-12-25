// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { DeleteOutlined, EditOutlined, EyeOutlined } from '@ant-design/icons';
import { Button, Modal, Space, Tag } from 'antd';
import type { TableProps } from 'antd';
import { EnumTag } from '../../components/EnumTag';
import { when } from '../../utils/time';
import type { AlertRuleView } from '../../api/api';
import { t, type MessageKey } from '../../i18n/i18n';

/**
 * The four alert tables' columns. Every action column reads the screen's write permission and busy flag,
 * and hands the actual write back through the handlers - the factories stay dumb, the screen stays the
 * one place the calls are made.
 */
export function alertRuleColumns(handlers: {
  canWriteRules: boolean;
  busy: boolean;
  runPreview: (row: AlertRuleView) => void;
  editRule: (row: AlertRuleView) => void;
  silenceRule: (row: AlertRuleView) => void;
  removeRule: (row: AlertRuleView) => void;
}): TableProps<AlertRuleView>['columns'] {
  return [
    { title: t('alerts.column.name'), dataIndex: 'name', ellipsis: true },
    {
      title: t('alerts.column.type'),
      dataIndex: 'type',
      width: 170,
      render: (value: string) => <EnumTag domain="alertRuleType" value={value} />,
    },
    {
      title: t('alerts.column.severity'),
      dataIndex: 'severity',
      width: 110,
      render: (value: string) => (
        <Tag color={value === 'CRITICAL' ? 'red' : value === 'WARNING' ? 'orange' : 'blue'}>
          {t(`alerts.severity.${value}` as MessageKey)}
        </Tag>
      ),
    },
    {
      title: t('alerts.column.enabled'),
      dataIndex: 'enabled',
      width: 90,
      render: (value: boolean) => (value ? t('alerts.on') : t('alerts.off')),
    },
    {
      title: t('alerts.column.silentUntil'),
      dataIndex: 'silentUntilEpochMillis',
      width: 170,
      render: (value: string | null) => (value === null ? '—' : when(value)),
    },
    {
      title: t('alerts.column.actions'),
      key: 'actions',
      width: 280,
      render: (_: unknown, row: AlertRuleView) => (
        <Space size={4}>
          <Button
            size="small"
            icon={<EyeOutlined />}
            disabled={handlers.busy}
            onClick={() => handlers.runPreview(row)}
          >
            {t('alerts.action.preview')}
          </Button>
          <Button
            size="small"
            icon={<EditOutlined />}
            disabled={!handlers.canWriteRules}
            onClick={() => handlers.editRule(row)}
          >
            {t('alerts.action.edit')}
          </Button>
          <Button
            size="small"
            disabled={!handlers.canWriteRules}
            onClick={() => handlers.silenceRule(row)}
          >
            {t('alerts.action.silence')}
          </Button>
          <Button
            size="small"
            danger
            icon={<DeleteOutlined />}
            disabled={!handlers.canWriteRules || handlers.busy}
            onClick={() => {
              Modal.confirm({
                title: t('alerts.removeRule'),
                content: row.name,
                okText: t('alerts.action.delete'),
                cancelText: t('common.rethink'),
                okButtonProps: { danger: true },
                onOk: () => handlers.removeRule(row),
              });
            }}
          >
            {t('alerts.action.delete')}
          </Button>
        </Space>
      ),
    },
  ];
}

export { alertChannelColumns, alertDeliveryColumns, alertEventColumns } from './viewColumns';
