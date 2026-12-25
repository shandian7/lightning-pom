// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { KeyOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Form, Input, Space, Typography } from 'antd';
import { useState } from 'react';
import { t } from '../../i18n/i18n';

/** What one verification attempt answered. `failed` is anything the card cannot name; the console shows it. */
export type VerifyOutcome = 'ok' | 'invalid' | 'replayed' | 'failed';

/**
 * The OIDC session's unfinished second factor. Unlike the password card, there is nothing to re-submit: the
 * issuer already proved the person, and the session exists only to carry this code. The card therefore has one
 * field, a sign-out escape, and no way back to the issuer - retrying the whole flow is the browser's back button.
 */
export function VerifyMfaCard(props: {
  busy: boolean;
  onVerify: (code: string) => Promise<VerifyOutcome>;
  onSignOut: () => void;
}) {
  const [problem, setProblem] = useState<'invalid' | 'replayed' | null>(null);

  const submit = async (values: { code: string }) => {
    const outcome = await props.onVerify(values.code.trim());
    setProblem(outcome === 'invalid' ? 'invalid' : outcome === 'replayed' ? 'replayed' : null);
  };

  return (
    <Card title={t('mfaVerify.title')}>
      <Typography.Paragraph type="secondary">{t('mfaVerify.explainer')}</Typography.Paragraph>
      {problem !== null ? (
        <Alert
          type="error"
          showIcon
          title={t(problem === 'invalid' ? 'mfaVerify.invalid' : 'mfaVerify.replayed')}
          style={{ marginBottom: 'var(--lp-space-4)' }}
        />
      ) : null}
      <Form layout="vertical" onFinish={submit} disabled={props.busy}>
        <Form.Item
          name="code"
          label={t('mfaVerify.code')}
          rules={[{ required: true, message: t('mfaVerify.needCode') }]}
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
              {t('mfaVerify.submit')}
            </Button>
            <Button onClick={props.onSignOut} disabled={props.busy}>
              {t('mfaVerify.signOut')}
            </Button>
          </Space>
        </Form.Item>
      </Form>
    </Card>
  );
}
