// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Form, Input, InputNumber, Select, Switch } from 'antd';
import { useCallback, useState } from 'react';
import {
  createAlertChannel,
  isFailure,
  unreachableFailure,
  updateAlertChannel,
} from '../../api/api';
import type { AlertChannelView } from '../../api/api';
import { useReporter } from '../../components/FailureReporter';
import { useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { t } from '../../i18n/i18n';
import { EditorDrawer } from './EditorDrawer';
import {
  defaultValues,
  storedValues,
  submittedValues,
  type ChannelValues,
} from './channelEditorModel';
import { useEditorDraft } from './useEditorDraft';

export function ChannelEditor(props: {
  open: boolean;
  editing: AlertChannelView | null;
  onClose: () => void;
  onSaved: () => void;
}) {
  const writeFailure = useLocalWriteFailure(useReporter(), 'alerts.channel');
  const [form] = Form.useForm<ChannelValues>();
  const [busy, setBusy] = useState(false);
  const { draft, setDraft, requestClose } = useEditorDraft<ChannelValues>({
    form,
    open: props.open,
    editing: props.editing,
    buildInitial: () => (props.editing === null ? defaultValues() : storedValues(props.editing)),
    submitted: submittedValues,
    clearFailure: writeFailure.clear,
    onClose: props.onClose,
  });
  const kind = draft?.kind ?? 'WEBHOOK';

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
    <EditorDrawer
      title={props.editing === null ? t('alerts.action.createChannel') : t('alerts.action.edit')}
      open={props.open}
      busy={busy}
      onClose={requestClose}
      onSubmit={() => void submit()}
      failure={writeFailure.failure}
      onClear={writeFailure.clear}
    >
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
                options={['GENERIC', 'DINGTALK', 'WECOM', 'FEISHU'].map((value) => ({
                  value,
                  label: value,
                }))}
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
    </EditorDrawer>
  );
}
