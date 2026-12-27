// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Drawer, Form, Input, InputNumber, Radio, Typography } from 'antd';
import { useEffect } from 'react';
import type { AssetAuthType, AssetView, AssetWrite } from '../../api/api';
import { t } from '../../i18n/i18n';

/** The machine form's values: the write shape plus the secret-mode switch the two secret fields hang on. */
export type AssetForm = AssetWrite & { authMode: AssetAuthType };

/**
 * The form's values as the write the API takes. A password edit without a new secret keeps the old one;
 * a key edit carries the key only when one was typed.
 */
export function assetWriteRequest(values: AssetForm): AssetWrite {
  const request: AssetWrite = {
    name: values.name,
    host: values.host,
    port: values.port,
    username: values.username,
    ...(values.remark === undefined ? {} : { remark: values.remark }),
  };
  if (values.authMode === 'PASSWORD') {
    if (values.password) {
      request.password = values.password;
    }
  } else if (values.privateKey) {
    request.privateKey = values.privateKey;
    if (values.passphrase !== undefined) {
      request.passphrase = values.passphrase;
    }
  }
  return request;
}

/**
 * The create/edit drawer of the machine roster. The form instance lives here: opening is declarative
 * (a new machine gets the port and password defaults, an edit gets the row's values), and any close
 * resets the fields, so a cancelled edit never leaks into the next opening.
 */
export function AssetDrawer(props: {
  editing: AssetView | 'new' | null;
  busy: string | null;
  onClose: () => void;
  onSave: (values: AssetForm) => void;
}) {
  const [form] = Form.useForm<AssetForm>();
  const authMode = Form.useWatch('authMode', form) ?? 'PASSWORD';
  const editing = props.editing;

  useEffect(() => {
    form.resetFields();
    if (editing === 'new') {
      form.setFieldsValue({ authMode: 'PASSWORD', port: 22 });
    } else if (editing !== null) {
      form.setFieldsValue({
        name: editing.name,
        host: editing.host,
        port: editing.port,
        username: editing.username,
        ...(editing.remark == null ? {} : { remark: editing.remark }),
        authMode: editing.authType,
      });
    }
  }, [editing, form]);

  return (
    <Drawer
      title={t(editing === 'new' ? 'assets.create' : 'assets.edit')}
      open={editing !== null}
      size={520}
      onClose={props.onClose}
    >
      <Form form={form} layout="vertical" onFinish={props.onSave} disabled={props.busy === 'save'}>
        <Form.Item
          name="name"
          label={t('assets.name')}
          rules={[{ required: true, message: t('assets.needName') }]}
        >
          <Input />
        </Form.Item>
        <Form.Item
          name="host"
          label={t('assets.address')}
          rules={[{ required: true, message: t('assets.needHost') }]}
        >
          <Input placeholder="10.0.0.1 or host.example" />
        </Form.Item>
        <Form.Item
          name="port"
          label={t('assets.port')}
          rules={[{ required: true, message: t('assets.needPort') }]}
        >
          <InputNumber min={1} max={65535} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item
          name="username"
          label={t('assets.username')}
          rules={[{ required: true, message: t('assets.needUsername') }]}
        >
          <Input autoComplete="off" />
        </Form.Item>
        <Form.Item name="authMode" label={t('assets.authMode')}>
          <Radio.Group
            options={[
              { label: t('assets.auth.password'), value: 'PASSWORD' },
              { label: t('assets.auth.key'), value: 'KEY' },
            ]}
          />
        </Form.Item>
        {authMode === 'PASSWORD' ? (
          <Form.Item
            name="password"
            label={t('assets.password')}
            rules={editing === 'new' ? [{ required: true, message: t('assets.needSecret') }] : []}
          >
            <Input.Password autoComplete="new-password" />
          </Form.Item>
        ) : (
          <>
            <Form.Item
              name="privateKey"
              label={t('assets.privateKey')}
              rules={editing === 'new' ? [{ required: true, message: t('assets.needSecret') }] : []}
            >
              <Input.TextArea rows={5} spellCheck={false} />
            </Form.Item>
            <Form.Item name="passphrase" label={t('assets.passphrase')}>
              <Input.Password autoComplete="new-password" />
            </Form.Item>
          </>
        )}
        {editing === 'new' ? null : (
          <Typography.Paragraph type="secondary">{t('assets.secretKeep')}</Typography.Paragraph>
        )}
        <Form.Item name="remark" label={t('assets.remark')}>
          <Input />
        </Form.Item>
        <Form.Item style={{ marginBottom: 'var(--lp-space-0)' }}>
          <Button type="primary" htmlType="submit" loading={props.busy === 'save'}>
            {t('assets.save')}
          </Button>
        </Form.Item>
      </Form>
    </Drawer>
  );
}
