import { Alert, Button, Drawer, Form, Input, InputNumber, Select, Space, Switch } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import {
  createAlertChannel,
  isFailure,
  unreachableFailure,
  updateAlertChannel,
} from '../../api/api';
import type { AlertChannelView } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { t } from '../../i18n/i18n';

type ChannelValues = {
  name: string;
  kind: 'EMAIL' | 'WEBHOOK';
  provider: 'GENERIC' | 'DINGTALK' | 'WECOM';
  enabled: boolean;
  emailHost: string;
  emailPort: number;
  emailUsername: string;
  emailPassword: string;
  emailFrom: string;
  emailFromName: string;
  emailTo: string;
  emailSecurity: string;
  webhookUrl: string;
  signingSecret: string;
};

function defaultValues(): ChannelValues {
  return {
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
  };
}

function storedValues(channel: AlertChannelView): ChannelValues {
  return {
    ...defaultValues(),
    name: channel.name,
    kind: channel.kind,
    provider: channel.provider ?? 'GENERIC',
    enabled: channel.enabled,
  };
}

/** The active channel shape is what the write sends; the other shape's hidden inputs are irrelevant. */
function submittedValues(values: Partial<ChannelValues> | undefined): Partial<ChannelValues> {
  const common: Partial<ChannelValues> = {
    name: values?.name,
    kind: values?.kind,
    enabled: values?.enabled,
  };
  if (values?.kind === 'EMAIL') {
    return {
      ...common,
      emailHost: values.emailHost,
      emailPort: values.emailPort,
      emailUsername: values.emailUsername,
      emailPassword: values.emailPassword,
      emailFrom: values.emailFrom,
      emailFromName: values.emailFromName,
      emailTo: values.emailTo,
      emailSecurity: values.emailSecurity,
    };
  }
  return {
    ...common,
    provider: values?.provider,
    webhookUrl: values?.webhookUrl,
    signingSecret: values?.signingSecret,
  };
}

export function ChannelEditor(props: {
  open: boolean;
  editing: AlertChannelView | null;
  report: Reporter;
  onClose: () => void;
  onSaved: () => void;
}) {
  const writeFailure = useLocalWriteFailure(props.report, 'alerts.channel');
  const [form] = Form.useForm<ChannelValues>();
  const [busy, setBusy] = useState(false);
  const [draft, setDraft] = useState<Partial<ChannelValues> | null>(null);
  const kind = draft?.kind ?? 'WEBHOOK';
  const initial = props.editing === null ? defaultValues() : storedValues(props.editing);
  const dirty =
    props.open &&
    draft !== null &&
    JSON.stringify(submittedValues(draft)) !== JSON.stringify(submittedValues(initial));
  const requestClose = useDirtyClose(dirty, props.onClose);

  useEffect(() => {
    if (!props.open) {
      setDraft(null);
      return;
    }
    form.resetFields();
    form.setFieldsValue(props.editing === null ? defaultValues() : storedValues(props.editing));
    writeFailure.clear();
    setDraft(form.getFieldsValue(true));
  }, [form, props.editing, props.open, writeFailure.clear]);

  const submit = useCallback(async () => {
    const values = await form.validateFields().catch(() => null);
    if (values === null) {
      return;
    }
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
    try {
      const answer =
        props.editing === null
          ? await createAlertChannel(body)
          : await updateAlertChannel(props.editing.id, body);
      if (isFailure(answer)) {
        writeFailure.note(answer);
        return;
      }
      writeFailure.note(null);
      props.onSaved();
    } catch (cause) {
      writeFailure.note(unreachableFailure(cause));
    } finally {
      setBusy(false);
    }
  }, [form, props, writeFailure.note]);

  return (
    <Drawer
      title={props.editing === null ? t('alerts.action.createChannel') : t('alerts.action.edit')}
      size={520}
      open={props.open}
      onClose={requestClose}
      extra={
        <Space>
          <Button onClick={requestClose}>{t('common.cancel')}</Button>
          <Button type="primary" loading={busy} onClick={() => void submit()}>
            {t('alerts.save')}
          </Button>
        </Space>
      }
    >
      <LocalWriteFailure failure={writeFailure.failure} onClose={writeFailure.clear} />
      {props.editing !== null ? (
        // Reads never return the credential fields, so an edit starts blank; without this note the
        // operator cannot tell "not yet typed" from "stored value is empty".
        <Alert
          type="warning"
          style={{ marginBottom: 'var(--lp-space-4)' }}
          title={t('alerts.channels.editSecretHint')}
        />
      ) : null}
      <Form
        form={form}
        layout="vertical"
        disabled={busy}
        onValuesChange={(_, values) => setDraft(values)}
      >
        <Form.Item name="name" label={t('alerts.column.name')} rules={[{ required: true }]}>
          <Input />
        </Form.Item>
        <Form.Item name="kind" label={t('alerts.column.kind')}>
          <Select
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
