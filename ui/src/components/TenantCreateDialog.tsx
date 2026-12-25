// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Form, type FormInstance, Input, Modal } from 'antd';
import { t } from '../i18n/i18n';

/** The create-tenant dialog kept outside the switcher; the switcher owns the form instance and reload. */
export function TenantCreateDialog(props: {
  open: boolean;
  creating: boolean;
  form: FormInstance<{ displayName: string }>;
  onCancel: () => void;
  onFinish: (values: { displayName: string }) => void;
}) {
  return (
    <Modal
      open={props.open}
      title={t('org.tenant.createTitle')}
      okText={t('org.tenant.create')}
      cancelText={t('common.rethink')}
      confirmLoading={props.creating}
      onOk={() => props.form.submit()}
      onCancel={props.onCancel}
    >
      <Form form={props.form} layout="vertical" onFinish={props.onFinish} disabled={props.creating}>
        <Form.Item
          name="displayName"
          label={t('common.name')}
          rules={[{ required: true, message: t('org.tenant.needDisplayName') }]}
        >
          <Input placeholder={t('org.tenant.displayName')} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
