// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Form, Input, InputNumber, Modal } from 'antd';
import { t } from '../../../i18n/i18n';
import type { KbDatasetView } from '../../../api/api';
import type { DatasetBody } from './model';

export function DatasetModal(props: {
  open: boolean;
  editing: KbDatasetView | null;
  form: ReturnType<typeof Form.useForm<DatasetBody>>[0];
  busy: boolean;
  onCancel: () => void;
  onFinish: (values: DatasetBody) => void;
}) {
  return (
    <Modal
      open={props.open}
      title={props.editing ? t('kb.dataset.edit') : t('kb.dataset.create')}
      onCancel={props.onCancel}
      footer={null}
      destroyOnHidden
    >
      <Form
        form={props.form}
        layout="vertical"
        onFinish={props.onFinish}
        initialValues={{ topK: 5, scoreThreshold: 0.3 }}
      >
        <Form.Item name="name" label={t('kb.dataset.name')} rules={[{ required: true }]}>
          <Input maxLength={200} />
        </Form.Item>
        <Form.Item name="description" label={t('kb.dataset.description')}>
          <Input.TextArea rows={2} maxLength={500} />
        </Form.Item>
        <Form.Item name="topK" label={t('kb.dataset.topK')}>
          <InputNumber min={1} max={50} />
        </Form.Item>
        <Form.Item name="scoreThreshold" label={t('kb.dataset.threshold')}>
          <InputNumber min={0} max={1} step={0.05} />
        </Form.Item>
        <Button type="primary" htmlType="submit" loading={props.busy}>
          {t('kb.action.save')}
        </Button>
      </Form>
    </Modal>
  );
}
