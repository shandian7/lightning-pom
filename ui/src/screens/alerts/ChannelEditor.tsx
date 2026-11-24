import { Button, Drawer, Form, Input, InputNumber, Select, Space, Switch } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import { createAlertChannel, isFailure, updateAlertChannel } from '../../api/api';
import type { AlertChannelView } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { t } from '../../i18n/i18n';

export function ChannelEditor(props: {
  open: boolean;
  editing: AlertChannelView | null;
  report: Reporter;
  onClose: () => void;
  onSaved: () => void;
}) {
  const onFailure = props.report('alerts.channel');
  const [form] = Form.useForm();
  const [kind, setKind] = useState<'EMAIL' | 'WEBHOOK'>('WEBHOOK');
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    if (!props.open) {
      return;
    }
    const channel = props.editing;
    setKind(channel?.kind ?? 'WEBHOOK');
    form.setFieldsValue(
      channel === null
        ? {
            name: '',
            kind: 'WEBHOOK',
            provider: 'GENERIC',
            enabled: true,
            emailHost: '',
            emailPort: 587,
            emailUsername: '',
            emailPassword: '',
            emailFrom: '',
            emailFromName: '',
            emailTo: '',
            emailSecurity: 'STARTTLS',
            webhookUrl: '',
            signingSecret: '',
          }
        : {
            name: channel.name,
            kind: channel.kind,
            provider: channel.provider ?? 'GENERIC',
            enabled: channel.enabled,
            webhookUrl: '',
            signingSecret: '',
          },
    );
  }, [form, props.editing, props.open]);

  const submit = useCallback(async () => {
    const values = await form.validateFields();
    const body =
      values.kind === 'EMAIL'
        ? {
            name: values.name,
            kind: 'EMAIL',
            enabled: values.enabled,
            email: {
              host: values.emailHost,
              port: values.emailPort,
              username: values.emailUsername,
              password: values.emailPassword,
              fromAddress: values.emailFrom,
              fromName: values.emailFromName,
              toAddress: values.emailTo,
              security: values.emailSecurity,
              timeoutMillis: 10000,
            },
          }
        : {
            name: values.name,
            kind: 'WEBHOOK',
            provider: values.provider,
            enabled: values.enabled,
            webhook: {
              url: values.webhookUrl,
              provider: values.provider,
              signingSecret: values.signingSecret,
              timeoutMillis: 10000,
            },
          };
    setBusy(true);
    const answer =
      props.editing === null
        ? await createAlertChannel(body)
        : await updateAlertChannel(props.editing.id, body);
    setBusy(false);
    if (isFailure(answer)) {
      onFailure(answer);
      return;
    }
    onFailure(null);
    props.onSaved();
  }, [form, onFailure, props]);

  return (
    <Drawer
      title={props.editing === null ? t('alerts.action.createChannel') : t('alerts.action.edit')}
      size={520}
      open={props.open}
      onClose={props.onClose}
      extra={
        <Space>
          <Button onClick={props.onClose}>{t('common.cancel')}</Button>
          <Button type="primary" loading={busy} onClick={() => void submit()}>
            {t('alerts.save')}
          </Button>
        </Space>
      }
    >
      <Form form={form} layout="vertical">
        <Form.Item name="name" label={t('alerts.column.name')} rules={[{ required: true }]}>
          <Input />
        </Form.Item>
        <Form.Item name="kind" label={t('alerts.column.kind')}>
          <Select
            onChange={(value: 'EMAIL' | 'WEBHOOK') => setKind(value)}
            options={[
              { value: 'WEBHOOK', label: 'WEBHOOK' },
              { value: 'EMAIL', label: 'EMAIL' },
            ]}
          />
        </Form.Item>
        {kind === 'WEBHOOK' ? (
          <>
            <Form.Item name="provider" label={t('alerts.column.provider')}>
              <Select
                options={['GENERIC', 'DINGTALK', 'WECOM'].map((value) => ({ value, label: value }))}
              />
            </Form.Item>
            <Form.Item
              name="webhookUrl"
              label={t('alerts.field.webhookUrl')}
              rules={[{ required: true }]}
            >
              <Input />
            </Form.Item>
            <Form.Item name="signingSecret" label={t('alerts.field.signingSecret')}>
              <Input.Password />
            </Form.Item>
          </>
        ) : (
          <>
            <Form.Item
              name="emailHost"
              label={t('alerts.field.emailHost')}
              rules={[{ required: true }]}
            >
              <Input />
            </Form.Item>
            <Form.Item name="emailPort" label={t('alerts.field.port')}>
              <InputNumber min={1} max={65535} style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item name="emailUsername" label={t('alerts.field.username')}>
              <Input />
            </Form.Item>
            <Form.Item name="emailPassword" label={t('alerts.field.password')}>
              <Input.Password />
            </Form.Item>
            <Form.Item name="emailFrom" label={t('alerts.field.from')} rules={[{ required: true }]}>
              <Input />
            </Form.Item>
            <Form.Item name="emailFromName" label={t('alerts.field.fromName')}>
              <Input />
            </Form.Item>
            <Form.Item name="emailTo" label={t('alerts.field.to')} rules={[{ required: true }]}>
              <Input />
            </Form.Item>
            <Form.Item name="emailSecurity" label={t('alerts.field.security')}>
              <Select
                options={['STARTTLS', 'TLS', 'NONE'].map((value) => ({ value, label: value }))}
              />
            </Form.Item>
          </>
        )}
        <Form.Item name="enabled" label={t('alerts.column.enabled')} valuePropName="checked">
          <Switch />
        </Form.Item>
      </Form>
    </Drawer>
  );
}
