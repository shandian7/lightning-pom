import { Button, Form, Input, Modal, Select, Typography } from 'antd';
import { useEffect, useRef } from 'react';
import { MIN_PASSWORD_LENGTH, type Member, type RoleView } from '../../api/api';
import { t } from '../../i18n/i18n';

/**
 * Clear the dialog's form when it closes. The reset waits for a real close - a target that was set and
 * then dropped - because resetFields on an instance whose Modal never mounted reads as unconnected.
 */
function useResetOnClose(form: { resetFields: () => void }, target: unknown) {
  const hadTarget = useRef(false);
  useEffect(() => {
    if (target !== null && target !== undefined) {
      hadTarget.current = true;
      return;
    }
    if (hadTarget.current) {
      form.resetFields();
      hadTarget.current = false;
    }
  }, [target, form]);
}

/**
 * The three write dialogs of the member roster. Each owns its form instance and clears it when the
 * dialog closes, so a cancelled edit never leaks into the next opening; the card keeps only the
 * targets and the submit callbacks.
 */
export function ResetPasswordModal(props: {
  target: Member | null;
  acting: string | null;
  onSubmit: (values: { password: string }) => void;
  onClose: () => void;
}) {
  const [form] = Form.useForm<{ password: string; confirm: string }>();
  useResetOnClose(form, props.target);
  return (
    <Modal
      title={
        props.target === null ? '' : t('org.members.resetTitle', { name: props.target.loginName })
      }
      open={props.target !== null}
      footer={null}
      onCancel={props.onClose}
    >
      <Typography.Paragraph type="secondary">{t('org.members.resetBody')}</Typography.Paragraph>
      <Form form={form} name="resetPassword" layout="vertical" onFinish={props.onSubmit}>
        <Form.Item
          name="password"
          label={t('org.password')}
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
        <Form.Item style={{ marginBottom: 'var(--lp-space-0)' }}>
          <Button
            type="primary"
            htmlType="submit"
            loading={props.target !== null && props.acting === `reset:${props.target.id}`}
          >
            {t('org.members.resetSubmit')}
          </Button>
        </Form.Item>
      </Form>
    </Modal>
  );
}

export function UnbindOidcModal(props: {
  target: Member | null;
  acting: string | null;
  onSubmit: (values: { issuer: string }) => void;
  onClose: () => void;
}) {
  const [form] = Form.useForm<{ issuer: string }>();
  useResetOnClose(form, props.target);
  return (
    <Modal
      title={
        props.target === null
          ? ''
          : t('org.members.oidcUnbindTitle', { name: props.target.loginName })
      }
      open={props.target !== null}
      footer={null}
      onCancel={props.onClose}
    >
      <Typography.Paragraph type="secondary">
        {t('org.members.oidcUnbindBody')}
      </Typography.Paragraph>
      <Form form={form} layout="vertical" onFinish={props.onSubmit}>
        <Form.Item
          name="issuer"
          label={t('org.members.oidcIssuer')}
          extra={t('org.members.oidcIssuerHint')}
          rules={[{ required: true, message: t('org.members.oidcNeedIssuer') }]}
        >
          <Input placeholder="https://sso.example.com/realms/acme" spellCheck={false} />
        </Form.Item>
        <Form.Item style={{ marginBottom: 'var(--lp-space-0)' }}>
          <Button
            danger
            type="primary"
            htmlType="submit"
            loading={props.target !== null && props.acting === `oidc:${props.target.id}`}
          >
            {t('org.members.oidcUnbindOk')}
          </Button>
        </Form.Item>
      </Form>
    </Modal>
  );
}

export function RolesModal(props: {
  target: Member | null;
  busy: boolean;
  options: RoleView[];
  selected: string[];
  onSelected: (ids: string[]) => void;
  onSave: () => void;
  onClose: () => void;
}) {
  return (
    <Modal
      title={
        props.target === null ? '' : t('org.members.rolesTitle', { name: props.target.loginName })
      }
      open={props.target !== null}
      onCancel={props.onClose}
      onOk={props.onSave}
      okText={t('common.save')}
      cancelText={t('common.cancel')}
      confirmLoading={props.busy}
    >
      <Typography.Paragraph type="secondary">
        {t('org.members.rolesExplainer')}
      </Typography.Paragraph>
      <Select
        aria-label={t('org.roles')}
        mode="multiple"
        style={{ width: '100%' }}
        value={props.selected}
        onChange={(value: string[]) => props.onSelected(value)}
        options={props.options.map((role) => ({ label: role.slug, value: role.id }))}
        placeholder={t('org.members.rolesPlaceholder')}
      />
    </Modal>
  );
}
