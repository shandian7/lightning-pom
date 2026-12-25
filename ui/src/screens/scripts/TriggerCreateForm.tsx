// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { PlusOutlined } from '@ant-design/icons';
import { Button, Form, Input, InputNumber, Select, Typography } from 'antd';
import type { FormInstance } from 'antd';
import type { Agent } from '../../api/api';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import type { TriggerForm } from './triggerModel';

export function TriggerCreateForm(props: {
  form: FormInstance<TriggerForm>;
  agents: Agent[];
  creating: boolean;
  onCreate: (values: TriggerForm) => void | Promise<void>;
}) {
  return (
    <Form
      form={props.form}
      layout="vertical"
      onFinish={(values) => void props.onCreate(values)}
      disabled={props.creating}
    >
      <h3 className="lp-section-title">{t('scripts.triggers.create')}</h3>
      <Form.Item
        name="name"
        label={t('common.name')}
        rules={[
          { required: true, message: t('scripts.triggers.needName') },
          { max: 64, message: t('scripts.triggers.nameTooLong') },
        ]}
      >
        <Input />
      </Form.Item>
      <Form.Item
        name="agentId"
        label={t('scripts.triggers.agent')}
        rules={[{ required: true, message: t('scripts.triggers.needAgent') }]}
      >
        <Select
          showSearch
          optionFilterProp="label"
          options={props.agents.map((agent) => ({ value: agent.id, label: agent.name }))}
          placeholder={t('scripts.triggers.agentPlaceholder')}
        />
      </Form.Item>
      <Form.Item name="variables" label={t('scripts.triggers.variables')}>
        <Input.TextArea rows={4} spellCheck={false} placeholder={'env=prod'} />
      </Form.Item>
      <Typography.Paragraph type="secondary">
        {t('scripts.triggers.variablesHint')}
      </Typography.Paragraph>
      <Form.Item
        name="minIntervalSeconds"
        label={t('scripts.triggers.interval')}
        initialValue={60}
        rules={[
          { type: 'number', min: 0, max: 86_400, message: t('scripts.triggers.intervalRange') },
        ]}
      >
        <InputNumber min={0} max={86_400} style={{ width: 200 }} />
      </Form.Item>
      <Form.Item name="expiresAt" label={t('scripts.triggers.expiresAt')}>
        <Input placeholder="2026-12-31T00:00:00Z" />
      </Form.Item>
      <Typography.Paragraph type="secondary">
        {t('scripts.triggers.expiresHint')}
      </Typography.Paragraph>
      <Form.Item style={{ marginBottom: 'var(--lp-space-0)' }}>
        {/* A trigger is a script-library write, the same action the library's own create button carries. */}
        <Can button="scripts.create">
          <Button type="primary" htmlType="submit" icon={<PlusOutlined />} loading={props.creating}>
            {t('scripts.triggers.create')}
          </Button>
        </Can>
      </Form.Item>
    </Form>
  );
}
