// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Form, Input } from 'antd';
import { MIN_PASSWORD_LENGTH } from '../../api/api';
import { t } from '../../i18n/i18n';

/** The password and confirmation pair shared by account creation and password reset. */
export function PasswordFields(props: { passwordLabel: Parameters<typeof t>[0] }) {
  return (
    <>
      <Form.Item
        name="password"
        label={t(props.passwordLabel)}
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
    </>
  );
}
