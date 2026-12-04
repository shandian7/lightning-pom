import { ApartmentOutlined, KeyOutlined, LockOutlined, UserOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Divider, Form, Input, Select, Space, Typography } from 'antd';
import { useEffect, useState } from 'react';
import {
  isFailure,
  readLoginTenants,
  readOidcStatus,
  type Failure,
  type LoginTenant,
  type SignInCredentials,
} from '../../api/api';
import { t } from '../../i18n/i18n';
import { clearOidcBindMarker } from './oidcBindFlow';

export type SignInOutcome = 'signedIn' | 'mfa' | 'failed';

function loginTenantChoices(
  configured: LoginTenant[],
  recent: string | null | undefined,
): LoginTenant[] {
  const remembered =
    recent && !configured.some((tenant) => tenant.tenant === recent)
      ? [{ tenant: recent, displayName: recent }]
      : [];
  return [...configured, ...remembered, { tenant: '', displayName: 'STANDALONE' }];
}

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
  initialTenant?: string | null;
  onSignIn: (values: SignInCredentials, code?: string) => Promise<SignInOutcome>;
}) {
  const [pending, setPending] = useState<SignInCredentials | null>(null);
  const [oidcDisplayName, setOidcDisplayName] = useState<string | null>(null);
  const [tenantChoices, setTenantChoices] = useState<LoginTenant[]>(() =>
    loginTenantChoices([], props.initialTenant),
  );
  // A refused OIDC status or tenant list used to be swallowed: the SSO button simply did not appear and
  // the dropdown stayed empty, which reads as "this deployment has neither" instead of "the read failed".
  const [readWarning, setReadWarning] = useState<Failure | null>(null);
  const [readEpoch, setReadEpoch] = useState(0);

  useEffect(() => {
    let alive = true;
    void Promise.all([readOidcStatus(), readLoginTenants()]).then(([oidc, tenants]) => {
      if (!alive) {
        return;
      }
      const failed = [oidc, tenants].find((answer) => isFailure(answer));
      setReadWarning(failed !== undefined && isFailure(failed) ? failed : null);
      if (!isFailure(oidc) && oidc.enabled) {
        setOidcDisplayName(oidc.displayName);
      }
      if (!isFailure(tenants)) {
        setTenantChoices(loginTenantChoices(tenants.tenants, props.initialTenant));
      }
    });
    return () => {
      alive = false;
    };
  }, [props.initialTenant, readEpoch]);

  const onCredentials = async (values: SignInCredentials) => {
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
          <Form.Item style={{ marginBottom: 'var(--lp-space-0)' }}>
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
      {readWarning !== null ? (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 'var(--lp-space-3)' }}
          title={t('signIn.optionsUnread')}
          action={
            <Button size="small" onClick={() => setReadEpoch((value) => value + 1)}>
              {t('common.refresh')}
            </Button>
          }
        />
      ) : null}
      <Form<SignInCredentials>
        layout="vertical"
        initialValues={{ tenant: props.initialTenant ?? '' }}
        onFinish={onCredentials}
        disabled={props.busy}
      >
        <Form.Item name="tenant" label={t('signIn.tenant')}>
          <Select
            aria-label={t('signIn.tenant')}
            suffix={<ApartmentOutlined />}
            options={tenantChoices.map((tenant) => ({
              value: tenant.tenant,
              label: tenant.displayName,
            }))}
          />
        </Form.Item>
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
