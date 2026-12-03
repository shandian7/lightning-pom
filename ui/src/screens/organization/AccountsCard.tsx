import { Alert, Button, Card, Form, Input, Select, Typography } from 'antd';
import { useCallback, useState } from 'react';
import {
  MIN_PASSWORD_LENGTH,
  TENANT_ROLES,
  createUser,
  isFailure,
  type CreatedUser,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { t } from '../../i18n/i18n';

export function AccountsCard(props: { report: Reporter; onCreated: () => void }) {
  const onWrite = props.report('org-account-write');
  const [busy, setBusy] = useState(false);
  const [created, setCreated] = useState<CreatedUser | null>(null);
  // The form is reset on success, so the password the operator just chose would be gone from the screen and
  // from any way to tell the new account owner what it is. It is echoed once, beside the id, with a copy.
  const [createdPassword, setCreatedPassword] = useState<string | null>(null);
  const [form] = Form.useForm<{
    loginName: string;
    displayName: string;
    password: string;
    confirm: string;
    roles: string[];
  }>();

  const onCreate = useCallback(
    async (values: {
      loginName: string;
      displayName: string;
      password: string;
      confirm: string;
      roles: string[];
    }) => {
      setBusy(true);
      const answer = await createUser({
        loginName: values.loginName,
        displayName: values.displayName,
        password: values.password,
        roles: values.roles,
      });
      setBusy(false);
      if (isFailure(answer)) {
        onWrite(answer);
        return;
      }
      onWrite(null);
      setCreated(answer);
      setCreatedPassword(values.password);
      form.resetFields();
      props.onCreated();
    },
    [form, onWrite, props],
  );

  return (
    <Card title={t('org.accounts.title')}>
      <Typography.Paragraph type="secondary">{t('org.accounts.explainer')}</Typography.Paragraph>
      {created !== null ? (
        <Alert
          type="success"
          showIcon
          closable
          style={{ marginBottom: 'var(--lp-space-3)' }}
          onClose={() => {
            setCreated(null);
            setCreatedPassword(null);
          }}
          title={t('org.accounts.created', { name: created.loginName })}
          description={
            <div>
              <div>
                {t('org.accounts.createdBody', {
                  id: created.id,
                  roles: created.roles.join(', '),
                })}
              </div>
              {createdPassword === null ? null : (
                <div>
                  {t('org.accounts.createdPassword')}
                  <Typography.Text code copyable={{ text: createdPassword }}>
                    {createdPassword}
                  </Typography.Text>
                </div>
              )}
            </div>
          }
        />
      ) : null}
      <Form form={form} name="createAccount" layout="vertical" onFinish={onCreate} disabled={busy}>
        <Form.Item
          name="loginName"
          label={t('org.accounts.loginName')}
          rules={[{ required: true, message: t('org.accounts.needLoginName') }]}
        >
          <Input autoComplete="off" />
        </Form.Item>
        <Form.Item
          name="displayName"
          label={t('org.members.displayName')}
          rules={[{ required: true, message: t('org.accounts.needDisplayName') }]}
        >
          <Input />
        </Form.Item>
        <Form.Item
          name="password"
          label={t('org.accounts.password')}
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
          label={t('org.password.confirm')}
          dependencies={['password']}
          rules={[
            { required: true, message: t('org.password.need') },
            ({ getFieldValue }) => ({
              validator: (_, value: string) =>
                value === undefined || value === getFieldValue('password')
                  ? Promise.resolve()
                  : Promise.reject(new Error(t('org.password.mismatch'))),
            }),
          ]}
        >
          <Input.Password autoComplete="new-password" />
        </Form.Item>
        <Form.Item
          name="roles"
          label={t('org.roles')}
          rules={[{ required: true, message: t('org.roles.need') }]}
        >
          <Select
            mode="multiple"
            options={TENANT_ROLES.map((role) => ({ label: role, value: role }))}
          />
        </Form.Item>
        <Form.Item style={{ marginBottom: 'var(--lp-space-0)' }}>
          <Button type="primary" htmlType="submit" loading={busy}>
            {t('org.accounts.create')}
          </Button>
        </Form.Item>
      </Form>
    </Card>
  );
}
