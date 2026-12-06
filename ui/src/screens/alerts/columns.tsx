import { DeleteOutlined, EditOutlined, EyeOutlined } from '@ant-design/icons';
import { Button, Modal, Popconfirm, Space, Tag } from 'antd';
import type { TableProps } from 'antd';
import { EnumTag } from '../../components/EnumTag';
import { IdentifierText } from '../../components/IdentifierText';
import { when } from '../../utils/time';
import type {
  AlertChannelView,
  AlertDeliveryView,
  AlertEventView,
  AlertRuleView,
} from '../../api/api';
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

export function alertChannelColumns(handlers: {
  canWriteChannels: boolean;
  busy: boolean;
  testChannel: (row: AlertChannelView) => void;
  editChannel: (row: AlertChannelView) => void;
  removeChannel: (row: AlertChannelView) => void;
}): TableProps<AlertChannelView>['columns'] {
  return [
    { title: t('alerts.column.name'), dataIndex: 'name', ellipsis: true },
    {
      title: t('alerts.column.kind'),
      dataIndex: 'kind',
      width: 110,
      render: (value: string) => <EnumTag domain="alertChannelKind" value={value} />,
    },
    {
      title: t('alerts.column.provider'),
      dataIndex: 'provider',
      width: 110,
      render: (v: string | null) => v ?? '—',
    },
    { title: t('alerts.column.endpoint'), dataIndex: 'endpointHint', ellipsis: true },
    {
      title: t('alerts.column.enabled'),
      dataIndex: 'enabled',
      width: 90,
      render: (value: boolean) => (value ? t('alerts.on') : t('alerts.off')),
    },
    {
      title: t('alerts.column.actions'),
      key: 'actions',
      width: 240,
      render: (_: unknown, row: AlertChannelView) => (
        <Space size={4}>
          <Popconfirm
            title={t('alerts.action.test')}
            okText={t('alerts.action.test')}
            cancelText={t('common.cancel')}
            onConfirm={() => handlers.testChannel(row)}
          >
            <Button size="small" disabled={!handlers.canWriteChannels || handlers.busy}>
              {t('alerts.action.test')}
            </Button>
          </Popconfirm>
          <Button
            size="small"
            icon={<EditOutlined />}
            disabled={!handlers.canWriteChannels}
            onClick={() => handlers.editChannel(row)}
          >
            {t('alerts.action.edit')}
          </Button>
          <Button
            size="small"
            danger
            disabled={!handlers.canWriteChannels || handlers.busy}
            onClick={() => {
              Modal.confirm({
                title: t('alerts.removeChannel'),
                content: row.name,
                okText: t('alerts.action.delete'),
                cancelText: t('common.rethink'),
                okButtonProps: { danger: true },
                onOk: () => handlers.removeChannel(row),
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

export function alertEventColumns(): TableProps<AlertEventView>['columns'] {
  return [
    {
      title: t('alerts.column.evaluatedAt'),
      dataIndex: 'evaluatedAtEpochMillis',
      width: 180,
      render: (value: string) => when(value),
    },
    {
      title: t('alerts.column.rule'),
      dataIndex: 'ruleId',
      ellipsis: true,
      render: (value: string) => <IdentifierText id={value} copyable />,
    },
    { title: t('alerts.column.target'), dataIndex: 'targetKey', ellipsis: true },
    {
      title: t('alerts.column.state'),
      dataIndex: 'state',
      width: 110,
      render: (value: string) => (
        <Tag color={value === 'FIRING' ? 'red' : 'green'}>
          {t(`alerts.state.${value}` as MessageKey)}
        </Tag>
      ),
    },
    { title: t('alerts.column.value'), dataIndex: 'value', width: 100 },
    { title: t('alerts.column.threshold'), dataIndex: 'threshold', width: 120 },
    {
      title: t('alerts.column.untrusted'),
      dataIndex: 'dataUntrusted',
      width: 110,
      render: (value: boolean) => (value ? t('alerts.yes') : '—'),
    },
    {
      title: t('alerts.column.evaluator'),
      dataIndex: 'evaluatorInstance',
      width: 180,
      ellipsis: true,
    },
  ];
}

export function alertDeliveryColumns(handlers: {
  canWriteRules: boolean;
  busy: boolean;
  resend: (row: AlertDeliveryView) => void;
}): TableProps<AlertDeliveryView>['columns'] {
  return [
    {
      title: t('alerts.column.createdAt'),
      dataIndex: 'createdAtEpochMillis',
      width: 180,
      render: (v: string) => when(v),
    },
    {
      title: t('alerts.column.kind'),
      dataIndex: 'kind',
      width: 90,
      render: (value: string) => <EnumTag domain="alertChannelKind" value={value} />,
    },
    {
      title: t('alerts.column.status'),
      dataIndex: 'status',
      width: 100,
      render: (value: string) => (
        <Tag color={value === 'DEAD' ? 'red' : value === 'SENT' ? 'green' : 'orange'}>
          {t(`alerts.delivery.${value}` as MessageKey)}
        </Tag>
      ),
    },
    { title: t('alerts.column.attempts'), dataIndex: 'attempts', width: 90 },
    { title: t('alerts.column.resends'), dataIndex: 'resendCount', width: 90 },
    {
      title: t('alerts.column.lastError'),
      dataIndex: 'lastError',
      ellipsis: true,
      render: (v: string | null) => v ?? '—',
    },
    {
      title: t('alerts.column.actions'),
      key: 'actions',
      width: 120,
      render: (_: unknown, row: AlertDeliveryView) => (
        <Popconfirm
          title={t('alerts.action.resend')}
          okText={t('alerts.action.resend')}
          cancelText={t('common.cancel')}
          onConfirm={() => handlers.resend(row)}
        >
          <Button size="small" disabled={!handlers.canWriteRules || handlers.busy}>
            {t('alerts.action.resend')}
          </Button>
        </Popconfirm>
      ),
    },
  ];
}
