// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Card, Form, Input, Segmented, Select } from 'antd';
import { useMemo } from 'react';
import { TENANT_ROLES, type FormerMembers } from '../../api/api';
import { MemberSelect } from '../../components/selectors/domainSelectors';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';

export type MemberGrantValues = {
  mode: 'userId' | 'loginName';
  userId?: string;
  loginName?: string;
  roles: string[];
};

/**
 * The "grant membership" form. The form instance lives with the caller so the roster's "fill from a
 * former member" button can prefill it; this card only draws the fields and reads the mode back.
 */
export function MemberGrantCard(props: {
  form: ReturnType<typeof Form.useForm<MemberGrantValues>>[0];
  acting: string | null;
  former?: FormerMembers | null;
  onGrant: (values: MemberGrantValues) => void;
}) {
  const grantMode = Form.useWatch('mode', props.form) ?? 'userId';
  const formerOptions = useMemo(
    () =>
      (props.former?.members ?? []).map((member) => ({
        value: member.id,
        label: member.displayName?.trim() || member.loginName,
        secondary: member.loginName,
      })),
    [props.former],
  );
  return (
    <Card
      size="small"
      title={t('org.members.grantTitle')}
      style={{ marginTop: 'var(--lp-space-3)' }}
    >
      <Form
        form={props.form}
        layout="vertical"
        initialValues={{ mode: 'userId' }}
        onFinish={props.onGrant}
      >
        <Form.Item name="mode" label={t('org.members.grantBy')}>
          <Segmented
            options={[
              { label: t('org.members.byId'), value: 'userId' },
              { label: t('org.members.byLoginName'), value: 'loginName' },
            ]}
          />
        </Form.Item>
        {grantMode === 'loginName' ? (
          <Form.Item
            name="loginName"
            label={t('org.members.loginName')}
            extra={t('org.members.loginNameHint')}
            rules={[{ required: true, message: t('org.members.needLoginName') }]}
          >
            <Input autoComplete="off" />
          </Form.Item>
        ) : (
          <Form.Item
            name="userId"
            label={t('org.members.id')}
            rules={[{ required: true, message: t('org.members.needUserId') }]}
          >
            <MemberSelect
              ariaLabel={t('org.members.id')}
              placeholder={t('org.members.idFromRoster')}
              initialOptions={formerOptions}
            />
          </Form.Item>
        )}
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
          <Can button="org.roles">
            <Button type="primary" htmlType="submit" loading={props.acting === 'grant'}>
              {t('org.members.grant')}
            </Button>
          </Can>
        </Form.Item>
      </Form>
    </Card>
  );
}
