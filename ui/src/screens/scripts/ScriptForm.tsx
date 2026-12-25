// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Form, Input, Radio, Space, Typography } from 'antd';
import type { FormInstance } from 'antd';
import type { ScriptKind } from '../../api/api';
import { t } from '../../i18n/i18n';

export type ScriptFormValues = {
  name: string;
  description?: string;
  body: string;
  kind: ScriptKind;
  defaultArgs?: string;
};

/**
 * The script fields, shared by the library's create drawer and the object page's 内容 tab. One form keeps the
 * two writers from drifting: the same required body, the same kind switch, the same length limits.
 */
export function ScriptForm(props: {
  form: FormInstance<ScriptFormValues>;
  busy: boolean;
  submitLabel: string;
  onFinish: (values: ScriptFormValues) => void;
  onCancel?: () => void;
}) {
  const kind = Form.useWatch('kind', props.form) ?? 'SHELL';
  return (
    <Form form={props.form} layout="vertical" onFinish={props.onFinish} disabled={props.busy}>
      <Form.Item
        name="name"
        label={t('common.name')}
        rules={[
          { required: true, message: t('scripts.needName') },
          { max: 64, message: t('scripts.nameTooLong') },
        ]}
      >
        <Input />
      </Form.Item>
      <Form.Item
        name="description"
        label={t('scripts.description')}
        rules={[{ max: 512, message: t('scripts.descriptionTooLong') }]}
      >
        <Input />
      </Form.Item>
      <Form.Item name="kind" label={t('scripts.kind')}>
        <Radio.Group
          options={[
            { label: t('scripts.kind.shell'), value: 'SHELL' },
            { label: t('scripts.kind.argv'), value: 'ARGV' },
          ]}
        />
      </Form.Item>
      <Form.Item
        name="body"
        label={t(kind === 'ARGV' ? 'scripts.argv' : 'scripts.body')}
        rules={[
          {
            required: true,
            message: t(kind === 'ARGV' ? 'scripts.needArgv' : 'scripts.needBody'),
          },
          {
            max: 65_536,
            message: t(kind === 'ARGV' ? 'scripts.argvTooLong' : 'scripts.bodyTooLong'),
          },
        ]}
      >
        <Input.TextArea rows={12} spellCheck={false} />
      </Form.Item>
      {kind === 'ARGV' ? (
        <Typography.Paragraph type="secondary">{t('scripts.argvHint')}</Typography.Paragraph>
      ) : null}
      <Form.Item
        name="defaultArgs"
        label={t('scripts.defaultArgs')}
        rules={[{ max: 512, message: t('scripts.defaultArgsTooLong') }]}
      >
        <Input />
      </Form.Item>
      <Typography.Paragraph type="secondary">{t('scripts.defaultArgsHint')}</Typography.Paragraph>
      <Form.Item style={{ marginBottom: 'var(--lp-space-0)' }}>
        <Space>
          <Button type="primary" htmlType="submit" loading={props.busy}>
            {props.submitLabel}
          </Button>
          {props.onCancel === undefined ? null : (
            <Button onClick={props.onCancel}>{t('scripts.content.cancelEdit')}</Button>
          )}
        </Space>
      </Form.Item>
    </Form>
  );
}
