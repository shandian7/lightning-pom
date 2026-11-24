import { KeyOutlined, LockOutlined, UserOutlined } from '@ant-design/icons';
import { Button, Card, Divider, Form, Input, Space, Typography } from 'antd';
import { useEffect, useState } from 'react';
import { isFailure, readOidcStatus } from '../../api/api';
import { t } from '../../i18n/i18n';
import { clearOidcBindMarker } from './oidcBindFlow';

export type SignInOutcome = 'signedIn' | 'mfa' | 'failed';

/**
 * Two steps, one card. The first submission may answer "this account needs a code"; the credentials stay in this
 * component's state for the second submission, which sends them again together with the code. Nothing about the
 * password is kept after a successful sign-in, because the card unmounts with the screen.
 *
 * <p>The external-issuer button is fetched rather than assumed: a deployment that has not configured OIDC never
 * shows it, and a failed status read hides it instead of offering a link that would answer 404. Clicking it is a
 * whole-page navigation, not a fetch - the browser has to follow the issuer's redirects itself.
 */
export function SignInCard(props: {
  busy: boolean;
  onSignIn: (
    values: { loginName: string; password: string },
    code?: string,
  ) => Promise<SignInOutcome>;
}) {
  const [pending, setPending] = useState<{ loginName: string; password: string } | null>(null);
  const [oidcDisplayName, setOidcDisplayName] = useState<string | null>(null);

  useEffect(() => {
    let alive = true;
    void readOidcStatus().then((answer) => {
      if (alive && !isFailure(answer) && answer.enabled) {
        setOidcDisplayName(answer.displayName);
      }
    });
    return () => {
      alive = false;
    };
  }, []);

  const onCredentials = async (values: { loginName: string; password: string }) => {
    const outcome = await props.onSignIn(values);
    if (outcome === 'mfa') {
      setPending(values);
    }
  };

  const onCode = async (values: { code: string }) => {
    if (pending !== null) {
      await props.onSignIn(pending, values.code.trim());
    }
  };

  if (pending !== null) {
    return (
      <Card title={t('signIn.codeTitle')} style={{ maxWidth: 420 }}>
        <Typography.Paragraph type="secondary">{t('signIn.codeExplainer')}</Typography.Paragraph>
        <Typography.Paragraph>
          <Typography.Text code>{pending.loginName}</Typography.Text>
        </Typography.Paragraph>
        <Form layout="vertical" onFinish={onCode} disabled={props.busy}>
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
          <Form.Item style={{ marginBottom: 0 }}>
            <Space>
              <Button type="primary" htmlType="submit" loading={props.busy}>
                {t('signIn.submitCode')}
              </Button>
              <Button onClick={() => setPending(null)} disabled={props.busy}>
                {t('signIn.back')}
              </Button>
            </Space>
          </Form.Item>
        </Form>
      </Card>
    );
  }

  return (
    <Card title={t('signIn')} style={{ maxWidth: 420 }}>
      <Form layout="vertical" onFinish={onCredentials} disabled={props.busy}>
        <Form.Item
          name="loginName"
          label={t('signIn.loginName')}
          rules={[{ required: true, message: t('signIn.needLoginName') }]}
        >
          <Input prefix={<UserOutlined />} autoComplete="username" />
        </Form.Item>
        <Form.Item
          name="password"
          label={t('signIn.password')}
          rules={[{ required: true, message: t('signIn.needPassword') }]}
        >
          <Input.Password prefix={<LockOutlined />} autoComplete="current-password" />
        </Form.Item>
        <Form.Item>
          <Button type="primary" htmlType="submit" block loading={props.busy}>
            {t('signIn')}
          </Button>
        </Form.Item>
      </Form>
      {oidcDisplayName !== null ? (
        <>
          <Divider plain>{t('signIn.oidcDivider')}</Divider>
          <Button href="/api/v1/oidc/authorize" block onClick={() => clearOidcBindMarker()}>
            {t('signIn.oidc', { name: oidcDisplayName })}
          </Button>
        </>
      ) : null}
    </Card>
  );
}
