// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Drawer, Form, Input, Select, Space, Tag, Typography } from 'antd';
import type { MenuView, RoleView } from '../../api/api';
import { LocalWriteFailure } from '../../components/LocalWriteFailure';
import { t } from '../../i18n/i18n';
import { ActionsGate, MenusGate } from './RoleEditorGates';
import { SLUG_PATTERN } from './roleEditorModel';
import { useRoleEditor } from './useRoleEditor';

export { mergedRoleActions } from './roleEditorModel';

/**
 * The role editor is the missing reader of the backend's menu catalog. A role's menus and actions are the
 * two things an operator actually grades; scopes are security surface and are cloned from a chosen template
 * on create, or carried unchanged through an edit, so changing a menu cannot silently widen a data scope.
 */
export function RoleEditor(props: {
  open: boolean;
  role: RoleView | null;
  roles: RoleView[];
  menus: MenuView[];
  onClose: () => void;
  onSaved: () => void;
}) {
  const editor = useRoleEditor({
    open: props.open,
    role: props.role,
    roles: props.roles,
    menus: props.menus,
    onClose: props.onClose,
    onSaved: props.onSaved,
  });
  const { form, saving, writeFailure, requestClose, chosenTemplate } = editor;

  return (
    <Drawer
      open={props.open}
      size="min(560px, 100vw)"
      title={
        props.role === null
          ? t('org.roles.editor.createTitle')
          : t('org.roles.editor.editTitle', { slug: props.role.slug })
      }
      onClose={requestClose}
      footer={
        <Space style={{ display: 'flex', justifyContent: 'flex-end' }}>
          <Button onClick={requestClose}>{t('common.cancel')}</Button>
          <Button type="primary" loading={saving} onClick={() => form.submit()}>
            {t('org.roles.editor.save')}
          </Button>
        </Space>
      }
    >
      <LocalWriteFailure failure={writeFailure.failure} onClose={writeFailure.clear} />
      <Form form={form} layout="vertical" onFinish={editor.submit} disabled={saving}>
        <Form.Item
          name="slug"
          label={t('org.roles.editor.slug')}
          extra={t('org.roles.editor.slugHint')}
          rules={[
            { required: true, message: t('org.roles.editor.needSlug') },
            {
              pattern: SLUG_PATTERN,
              message: t('org.roles.editor.slugInvalid'),
            },
          ]}
        >
          <Input
            disabled={props.role !== null}
            placeholder="delivery-operator"
            spellCheck={false}
          />
        </Form.Item>

        <Form.Item
          name="menus"
          label={t('org.roles.editor.menus')}
          extra={t('org.roles.editor.menusHint')}
        >
          <MenusGate
            ariaLabel={t('org.roles.editor.menus')}
            options={[
              { label: t('org.roles.editor.menuPages'), options: editor.pageOptions },
              { label: t('org.roles.editor.menuButtons'), options: editor.buttonOptions },
            ].filter((group) => group.options.length > 0)}
            onPicked={editor.onMenusChange}
          />
        </Form.Item>

        <Form.Item name="actions" label={t('org.roles.editor.actions')}>
          <ActionsGate
            ariaLabel={t('org.roles.editor.actions')}
            options={editor.actionOptions}
            onPick={(picked) => {
              // The select reports its whole checked list, the menus' own actions included. Those are the
              // menus', not the operator's - subtracting them keeps one touch of this select from turning
              // a menu-derived action into a hand-picked exemption its menu switch could never drop.
              const required = editor.requiredOfMenus(form.getFieldValue('menus'));
              editor.setManualActions(new Set([...picked].filter((code) => !required.has(code))));
            }}
          />
        </Form.Item>

        {props.role === null ? (
          <Form.Item
            name="template"
            label={t('org.roles.editor.template')}
            extra={t('org.roles.editor.templateHint')}
            rules={[{ required: true, message: t('org.roles.editor.needTemplate') }]}
          >
            <Select
              aria-label={t('org.roles.editor.template')}
              options={props.roles.map((role) => ({ value: role.id, label: role.slug }))}
              onChange={(value: string) => editor.setTemplate(value)}
            />
          </Form.Item>
        ) : null}

        <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-2)' }}>
          {t('org.roles.editor.scopesHint')}
        </Typography.Paragraph>
        <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
          {t('org.roles.editor.scopes')}
        </Typography.Text>
        <Space size={[4, 4]} wrap style={{ marginTop: 'calc(var(--lp-space-1) + 2px)' }}>
          {chosenTemplate === null
            ? null
            : Object.entries(chosenTemplate.scopes).map(([type, scope]) => (
                <Tag key={type}>
                  {type} · {scope.kind}
                  {scope.ids.length > 0 ? ` (${scope.ids.length})` : ''}
                </Tag>
              ))}
        </Space>
      </Form>
    </Drawer>
  );
}
