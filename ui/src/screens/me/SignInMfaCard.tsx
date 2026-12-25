// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { KeyOutlined } from '@ant-design/icons';
import { Button, Card, Form, Input, Space, Typography } from 'antd';
import type { SignInCredentials } from '../../api/api';
import { t } from '../../i18n/i18n';

export function SignInMfaCard(props: {
  pending: SignInCredentials;
  busy: boolean;
  onCode: (values: { code: string }) => void | Promise<void>;
  onBack: () => void;
}) {
  return (
    <Card title={t('signIn.codeTitle')}>
      <Typography.Paragraph type="secondary">{t('signIn.codeExplainer')}</Typography.Paragraph>
      <Typography.Paragraph>
        <Typography.Text code>{props.pending.loginName}</Typography.Text>
      </Typography.Paragraph>
      <Form layout="vertical" onFinish={props.onCode} disabled={props.busy}>
        <Form.Item
          name="code"
          label={t('signIn.code')}
          rules={[{ required: true, message: t('signIn.needCode') }]}
        >
          <Input
            prefix={<KeyOutlined />}
            autoComplete="one-time-code"
            inputMode="numeric"
            maxLength={6}
          />
        </Form.Item>
        <Form.Item style={{ marginBottom: 'var(--lp-space-0)' }}>
          <Space>
            <Button type="primary" htmlType="submit" loading={props.busy}>
              {t('signIn.submitCode')}
            </Button>
            <Button onClick={props.onBack} disabled={props.busy}>
              {t('signIn.back')}
            </Button>
          </Space>
        </Form.Item>
      </Form>
    </Card>
  );
}
