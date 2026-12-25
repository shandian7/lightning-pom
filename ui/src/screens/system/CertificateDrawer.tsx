// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Drawer, Form, Input, Select } from 'antd';
import type { FormInstance } from 'antd';
import { t } from '../../i18n/i18n';

export function CertificateDrawer(props: {
  open: boolean;
  form: FormInstance;
  busy: boolean;
  onClose: () => void;
  onSave: () => void;
}) {
  return (
    <Drawer
      title={t('system.action.addCertificate')}
      size={560}
      open={props.open}
      forceRender
      onClose={props.onClose}
      extra={
        <Button type="primary" loading={props.busy} onClick={props.onSave}>
          {t('system.action.save')}
        </Button>
      }
    >
      <Form form={props.form} layout="vertical">
        <Form.Item name="name" label={t('system.column.name')} rules={[{ required: true }]}>
          <Input maxLength={128} />
        </Form.Item>
        <Form.Item name="purpose" label={t('system.column.purpose')} rules={[{ required: true }]}>
          <Select options={['TLS', 'SIGNING'].map((value) => ({ value, label: value }))} />
        </Form.Item>
        <Form.Item
          name="certificatePem"
          label={t('system.certificate.pem')}
          rules={[{ required: true }]}
        >
          <Input.TextArea rows={6} />
        </Form.Item>
        <Form.Item
          name="privateKeyPem"
          label={t('system.certificate.key')}
          rules={[{ required: true }]}
        >
          <Input.TextArea rows={6} />
        </Form.Item>
      </Form>
    </Drawer>
  );
}
