// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { MailOutlined } from '@ant-design/icons';
import { Button, Card, Form, Input, Space, Typography } from 'antd';
import { MIN_PASSWORD_LENGTH } from '../../api/api';
import { t } from '../../i18n/i18n';

/**
 * The invitation's own sign-in screen: the one form in this console that both creates the account and opens
 * the session.
 *
 * <p>It is deliberately not a variant of `SignInCard`. There is no login name to type and no password to prove:
 * the invitation row already named the person, and the secret in the URL is what proves they were invited. The
 * only choice left is the password, which is also the reason this card exists rather than an administrator
 * handing one over.
 *
 * <p>A failure stays on the card as the shared alert; the form keeps its password so a length rule can be
 * fixed without re-typing the secret. The invitation itself is only consumed when the request succeeds, so a
 * refused attempt does not burn it.
 */
export function AcceptInviteCard(props: {
  code: string;
  busy: boolean;
  onAccept: (password: string) => Promise<'signedIn' | 'failed'>;
  onCancel: () => void;
}) {
  const [form] = Form.useForm<{ password: string; confirm: string }>();

  const onFinish = async (values: { password: string; confirm: string }) => {
    await props.onAccept(values.password);
  };

  return (
    <Card title={t('acceptInvite.title')} className="lp-gate-card--wide">
      <Typography.Paragraph type="secondary">{t('acceptInvite.explainer')}</Typography.Paragraph>
      <Typography.Paragraph>
        <MailOutlined /> <Typography.Text code>{props.code.slice(0, 12)}…</Typography.Text>
      </Typography.Paragraph>
      <Form form={form} layout="vertical" onFinish={onFinish} disabled={props.busy}>
        <Form.Item
          name="password"
          label={t('acceptInvite.password')}
          rules={[
            { required: true, message: t('org.password.need') },
            {
              min: MIN_PASSWORD_LENGTH,
              message: t('org.password.tooShort', { min: MIN_PASSWORD_LENGTH }),
            },
          ]}
        >
          <Input.Password autoComplete="new-password" />
        </Form.Item>
        <Form.Item
          name="confirm"
          label={t('acceptInvite.confirm')}
          dependencies={['password']}
          rules={[
            { required: true, message: t('org.password.need') },
            ({ getFieldValue }) => ({
              validator: (_, value: string) =>
                value === undefined || value === getFieldValue('password')
                  ? Promise.resolve()
                  : Promise.reject(new Error(t('acceptInvite.mismatch'))),
            }),
          ]}
        >
          <Input.Password autoComplete="new-password" />
        </Form.Item>
        <Space>
          <Button type="primary" htmlType="submit" loading={props.busy}>
            {t('acceptInvite.submit')}
          </Button>
          <Button onClick={props.onCancel}>{t('acceptInvite.cancel')}</Button>
        </Space>
      </Form>
    </Card>
  );
}
