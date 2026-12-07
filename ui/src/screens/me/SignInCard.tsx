import { ApartmentOutlined, KeyOutlined, LockOutlined, UserOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Divider, Form, Input, Select, Space, Typography } from 'antd';
import { useEffect, useState, type KeyboardEvent } from 'react';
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

/**
 * The offered choices are the server's - configured directory plus the reserved standalone entry. Names
 * arrive ready for display except on that reserved entry, which carries none so each locale can render it
 * its own way; a remembered last-use value is only a preselect, never a manufactured option.
 */
type TenantChoice = LoginTenant & { displayName: string };

/** The pre-sign-in link may name its tenant directly (?tenant=<id>). Only the UUID shape is accepted -
 *  membership is still proved by the login call itself, so this is a preselect and never an admission. */
function tenantFromQuery(): string | null {
  if (typeof window === 'undefined') return null;
  const candidate = new URLSearchParams(window.location.search).get('tenant')?.trim();
  if (!candidate) return null;
  return /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(candidate)
    ? candidate
    : null;
}

function loginTenantChoices(configured: LoginTenant[]): TenantChoice[] {
  return configured.map((tenant) => ({
    ...tenant,
    displayName: tenant.displayName?.trim()
      ? tenant.displayName
      : tenant.standalone
        ? t('signIn.tenantStandalone')
        : `${tenant.tenant.slice(0, 8)}…`,
  }));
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
  const [tenantChoices, setTenantChoices] = useState<TenantChoice[]>(() => loginTenantChoices([]));
  // A refused OIDC status or tenant list used to be swallowed: the SSO button simply did not appear and
  // the dropdown stayed empty, which reads as "this deployment has neither" instead of "the read failed".
  const [readWarning, setReadWarning] = useState<Failure | null>(null);
  const [readEpoch, setReadEpoch] = useState(0);
  // Caps Lock is invisible in a password field, and a refused sign-in for that reason alone reads as a
  // wrong password. The hint is state, not an alert: it only appears while the key is actually down.
  const [capsLock, setCapsLock] = useState(false);

  // The tenant form instance lets the remembered preselect be corrected once the server's list lands - a
  // value that is not one of the offered choices is dropped to the standalone empty value. This runs on
  // values only; it never rebuilds the form, so typing in progress is untouched.
  const [form] = Form.useForm<SignInCredentials>();
  // Read once per mount: the link's tenant stays the preselect even if it is not on the public directory.
  const [linkedTenant] = useState<string | null>(() => tenantFromQuery());
  useEffect(() => {
    if (tenantChoices.length === 0) return;
    const current = form.getFieldValue('tenant') as string | undefined;
    if (linkedTenant !== null && current === linkedTenant) return;
    if (current && !tenantChoices.some((tenant) => tenant.tenant === current)) {
      form.setFieldsValue({ tenant: '' });
    }
  }, [tenantChoices, form, linkedTenant]);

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
        setTenantChoices(loginTenantChoices(tenants.tenants));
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

  const onPasswordKey = (event: KeyboardEvent<HTMLInputElement>) => {
    setCapsLock(event.getModifierState('CapsLock'));
  };

  if (pending !== null) {
    return (
      <Card title={t('signIn.codeTitle')}>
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
    <Card title={t('signIn')}>
      <p className="lp-gate-signin-hint">{t('app.signinHint')}</p>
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
        form={form}
        layout="vertical"
        /* The preselect settles from the server's list without rebuilding the form: a rebuilt form would
           drop whatever the operator already typed while the directory was still loading. */
        initialValues={{ tenant: linkedTenant ?? props.initialTenant ?? '' }}
        onFinish={(values) =>
          // The single-tenant line is display-only (no field registered), so the submitted value is
          // filled here rather than from a control: the deployment's own tenant.
          onCredentials({
            ...values,
            // The link's tenant wins over the list-derived value: a hidden tenant is signed into by id even
            // though it never appears in the directory, and the login call re-proves membership either way.
            tenant:
              linkedTenant ??
              (tenantChoices.length <= 1 ? (tenantChoices[0]?.tenant ?? '') : values.tenant),
          })
        }
        disabled={props.busy}
      >
        {/* The tenant line always states where you are signing in. With a directory of two or more it is
            the selector; with only the deployment's own tenant it becomes a read-only field, so the
            deployment mode is still said out loud instead of silently dropped. */}
        {tenantChoices.length <= 1 ? (
          <Form.Item label={t('signIn.tenant')}>
            <Input
              className="lp-gate-tenant-static"
              readOnly
              tabIndex={-1}
              aria-label={t('signIn.tenant')}
              prefix={<ApartmentOutlined />}
              value={tenantChoices[0]?.displayName ?? t('signIn.tenantStandalone')}
            />
          </Form.Item>
        ) : (
          <Form.Item name="tenant" label={t('signIn.tenant')}>
            <Select
              aria-label={t('signIn.tenant')}
              prefix={<ApartmentOutlined />}
              options={tenantChoices.map((tenant) => ({
                value: tenant.tenant,
                label: tenant.displayName,
              }))}
            />
          </Form.Item>
        )}
        <Form.Item
          name="loginName"
          label={t('signIn.loginName')}
          rules={[{ required: true, message: t('signIn.needLoginName') }]}
        >
          <Input prefix={<UserOutlined />} autoComplete="username" autoFocus />
        </Form.Item>
        <Form.Item
          name="password"
          label={t('signIn.password')}
          rules={[{ required: true, message: t('signIn.needPassword') }]}
          extra={capsLock ? t('signIn.capsLock') : undefined}
        >
          <Input.Password
            prefix={<LockOutlined />}
            autoComplete="current-password"
            onKeyDown={onPasswordKey}
            onKeyUp={onPasswordKey}
            onBlur={() => setCapsLock(false)}
          />
        </Form.Item>
        <Form.Item>
          <Button type="primary" htmlType="submit" block loading={props.busy}>
            {t('signIn.submit')}
          </Button>
        </Form.Item>
      </Form>
      <Typography.Text type="secondary" className="lp-gate-forgot">
        {t('signIn.forgotHint')}
      </Typography.Text>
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
