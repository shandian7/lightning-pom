// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Form, Input, InputNumber, Modal, Select, Typography } from 'antd';
import type { FormInstance } from 'antd';
import { TENANT_ROLES, type CreatedInvitation } from '../../api/api';
import { t } from '../../i18n/i18n';

/** Create-invitation modal; the card owns submission and refresh. */
export function InvitationCreateModal(props: {
  open: boolean;
  submitting: boolean;
  form: FormInstance<{
    loginName: string;
    displayName?: string;
    roles: string[];
    ttlHours: number;
  }>;
  onCancel: () => void;
  onOk: () => void;
  onFinish: (values: {
    loginName: string;
    displayName?: string;
    roles: string[];
    ttlHours: number;
  }) => void;
}) {
  return (
    <Modal
      open={props.open}
      title={t('org.invitations.createTitle')}
      okText={t('org.invitations.create')}
      cancelText={t('common.rethink')}
      confirmLoading={props.submitting}
      onCancel={props.onCancel}
      onOk={props.onOk}
      destroyOnHidden
    >
      <Typography.Paragraph type="secondary">
        {t('org.invitations.createExplainer')}
      </Typography.Paragraph>
      <Form
        form={props.form}
        layout="vertical"
        onFinish={props.onFinish}
        initialValues={{ roles: ['OPERATOR'], ttlHours: 72 }}
      >
        <Form.Item
          name="loginName"
          label={t('org.invitations.loginName')}
          rules={[{ required: true, message: t('org.accounts.needLoginName') }]}
        >
          <Input autoComplete="off" />
        </Form.Item>
        <Form.Item
          name="displayName"
          label={t('org.invitations.displayName')}
          rules={[{ required: true, message: t('org.accounts.needDisplayName') }]}
        >
          <Input autoComplete="off" />
        </Form.Item>
        <Form.Item name="roles" label={t('org.invitations.roles')} rules={[{ required: true }]}>
          <Select
            mode="multiple"
            options={TENANT_ROLES.map((role) => ({ value: role, label: role }))}
          />
        </Form.Item>
        <Form.Item
          name="ttlHours"
          label={t('org.invitations.ttlHours')}
          extra={t('org.invitations.ttlHint')}
          rules={[{ required: true }]}
        >
          <InputNumber min={1} max={168} style={{ width: 160 }} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

/** One-time invitation link modal; never shown after this dialog closes. */
export function InvitationIssuedModal(props: {
  issued: CreatedInvitation | null;
  inviteLink: string;
  onClose: () => void;
  onCopy: () => void;
}) {
  return (
    <Modal
      open={props.issued !== null}
      title={t('org.invitations.secretTitle')}
      onCancel={props.onClose}
      onOk={props.onClose}
      okText={t('common.close')}
      cancelButtonProps={{ style: { display: 'none' } }}
    >
      <Typography.Paragraph type="secondary">
        {t('org.invitations.secretExplainer')}
      </Typography.Paragraph>
      <Typography.Paragraph>
        <Typography.Text code copyable={{ text: props.inviteLink }}>
          {props.inviteLink}
        </Typography.Text>
      </Typography.Paragraph>
      <Button onClick={props.onCopy}>{t('org.invitations.copy')}</Button>
    </Modal>
  );
}
