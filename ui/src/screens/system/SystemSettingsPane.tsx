// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Descriptions, Form, Input, Space } from 'antd';
import type { FormInstance } from 'antd';
import type { Failure, SystemInfo } from '../../api/api';
import { FailureAlert } from '../../components/FailureAlert';
import { t } from '../../i18n/i18n';

export function SystemSettingsPane(props: {
  info: SystemInfo | null;
  config: Record<string, string>;
  form: FormInstance;
  failure: Failure | undefined;
  busy: boolean;
  onDismissFailure: () => void;
  onRetry: () => void;
  onSave: () => void;
}) {
  return (
    <Space orientation="vertical" size={16} style={{ width: '100%' }}>
      {props.failure ? (
        <FailureAlert
          failure={props.failure}
          onClose={props.onDismissFailure}
          onRetry={props.onRetry}
          closable={false}
        />
      ) : null}
      <Descriptions
        size="small"
        column={3}
        items={[
          { label: t('system.info.version'), children: props.info?.version ?? '—' },
          { label: t('system.info.database'), children: props.info?.database ?? '—' },
          { label: t('system.info.instance'), children: props.info?.instance ?? '—' },
        ]}
      />
      <Form form={props.form} layout="vertical" initialValues={props.config}>
        <Form.Item name="site.name" label={t('system.config.siteName')}>
          <Input maxLength={64} />
        </Form.Item>
        <Form.Item name="site.base-url" label={t('system.config.baseUrl')}>
          <Input maxLength={512} />
        </Form.Item>
        <Button type="primary" loading={props.busy} onClick={props.onSave}>
          {t('system.action.save')}
        </Button>
      </Form>
    </Space>
  );
}
