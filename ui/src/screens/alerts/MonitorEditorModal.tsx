// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useState } from 'react';
import { Alert, Form, Input, InputNumber, Modal, Select, Space, Switch } from 'antd';
import {
  createMonitorItem,
  isFailure,
  updateMonitorItem,
  type AlertChannelView,
  type Failure,
  type MonitorItemView,
  type MonitorKind,
} from '../../api/api';
import { resolve, t } from '../../i18n/i18n';
import { kindLabel, MONITOR_KINDS, targetHint, type MonitorFormValues } from './monitorModel';

/** Create/edit dialog for one monitor item. A refused save keeps the dialog open with the reason beside it. */
export function MonitorEditorModal(props: {
  open: boolean;
  editing: MonitorItemView | null;
  channels: AlertChannelView[];
  onCancel: () => void;
  onSaved: () => void;
}) {
  const [saving, setSaving] = useState(false);
  const [failure, setFailure] = useState<Failure | null>(null);
  const [form] = Form.useForm<MonitorFormValues>();
  const kind = (Form.useWatch('kind', form) as MonitorKind | undefined) ?? 'HTTP';

  const resetFor = useCallback(
    (editing: MonitorItemView | null) => {
      setFailure(null);
      form.resetFields();
      if (editing) {
        form.setFieldsValue({
          name: editing.name,
          kind: editing.spec.kind,
          target: editing.spec.target,
          metric: editing.spec.metric ?? 'CPU',
          threshold: editing.spec.threshold,
          intervalMinutes: editing.spec.intervalMinutes,
          repeatMinutes: editing.spec.repeatMinutes,
          enabled: editing.enabled,
          channelIds: editing.channelIds,
        });
      } else {
        form.setFieldsValue({
          kind: 'HTTP',
          intervalMinutes: 5,
          repeatMinutes: 30,
          enabled: true,
          channelIds: [],
          threshold: null,
          metric: 'CPU',
        });
      }
    },
    [form],
  );

  useEffect(() => {
    if (props.open) {
      resetFor(props.editing);
    }
  }, [props.open, props.editing, resetFor]);

  const submit = async () => {
    let values: MonitorFormValues;
    try {
      values = await form.validateFields();
    } catch {
      return;
    }
    const body = {
      name: values.name,
      kind: values.kind,
      target: values.target,
      metric: values.kind === 'NODE_THRESHOLD' ? (values.metric ?? 'CPU') : null,
      threshold:
        values.kind === 'SSL' || values.kind === 'NODE_THRESHOLD'
          ? (values.threshold ?? null)
          : null,
      intervalMinutes: values.intervalMinutes,
      repeatMinutes: values.repeatMinutes,
      enabled: values.enabled,
      channelIds: values.channelIds ?? [],
    };
    setSaving(true);
    try {
      const result = props.editing
        ? await updateMonitorItem(props.editing.id, body)
        : await createMonitorItem(body);
      if (isFailure(result)) {
        setFailure(result);
        return;
      }
      props.onSaved();
    } finally {
      setSaving(false);
    }
  };

  return (
    <Modal
      open={props.open}
      title={props.editing ? t('alerts.monitor.edit') : t('alerts.monitor.action.create')}
      onCancel={props.onCancel}
      onOk={() => void submit()}
      confirmLoading={saving}
      okText={t('common.save')}
      cancelText={t('common.cancel')}
      destroyOnHidden
      width={640}
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        {failure ? <Alert type="error" showIcon title={resolve(failure.message)} /> : null}
        <Form form={form} layout="vertical">
          <Form.Item
            name="name"
            label={t('alerts.monitor.field.name')}
            rules={[{ required: true }]}
          >
            <Input maxLength={128} />
          </Form.Item>
          <Form.Item
            name="kind"
            label={t('alerts.monitor.field.kind')}
            rules={[{ required: true }]}
          >
            <Select
              options={MONITOR_KINDS.map((value) => ({ value, label: kindLabel(value) }))}
              disabled={props.editing !== null}
            />
          </Form.Item>
          <Form.Item
            name="target"
            label={t('alerts.monitor.field.target')}
            extra={targetHint(kind)}
            rules={[{ required: true }]}
          >
            <Input maxLength={512} />
          </Form.Item>
          {kind === 'NODE_THRESHOLD' ? (
            <Form.Item
              name="metric"
              label={t('alerts.monitor.field.metric')}
              rules={[{ required: true }]}
            >
              <Select
                options={[
                  { value: 'CPU', label: 'CPU' },
                  { value: 'MEMORY', label: 'MEMORY' },
                  { value: 'DISK', label: 'DISK' },
                ]}
              />
            </Form.Item>
          ) : null}
          {kind === 'SSL' || kind === 'NODE_THRESHOLD' ? (
            <Form.Item
              name="threshold"
              label={
                kind === 'SSL'
                  ? t('alerts.monitor.field.sslThreshold')
                  : t('alerts.monitor.field.nodeThreshold')
              }
              rules={[{ required: true }]}
            >
              <InputNumber style={{ width: '100%' }} min={1} max={kind === 'SSL' ? 365 : 100} />
            </Form.Item>
          ) : null}
          <Form.Item
            name="intervalMinutes"
            label={t('alerts.monitor.field.interval')}
            rules={[{ required: true }]}
          >
            <InputNumber style={{ width: '100%' }} min={1} max={1440} />
          </Form.Item>
          <Form.Item name="repeatMinutes" label={t('alerts.monitor.field.repeat')}>
            <InputNumber style={{ width: '100%' }} min={5} max={1440} />
          </Form.Item>
          <Form.Item name="channelIds" label={t('alerts.monitor.field.channels')}>
            <Select
              mode="multiple"
              allowClear
              options={props.channels.map((channel) => ({
                value: channel.id,
                label: channel.name,
              }))}
            />
          </Form.Item>
          <Form.Item
            name="enabled"
            label={t('alerts.monitor.field.enabled')}
            valuePropName="checked"
          >
            <Switch />
          </Form.Item>
        </Form>
      </Space>
    </Modal>
  );
}
