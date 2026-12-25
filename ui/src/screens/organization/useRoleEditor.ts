// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { App as AntApp, Form } from 'antd';
import { useEffect, useState } from 'react';
import { createRole, isFailure, updateRole, type MenuView, type RoleView } from '../../api/api';
import { useReporter } from '../../components/FailureReporter';
import { useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { t } from '../../i18n/i18n';
import { rolePageLabel } from './roleLabels';
import { mergedRoleActions, scopeBodies, snapshot, type EditorValues } from './roleEditorModel';

/** The role editor's form state, menu-derived actions and save path; the drawer renders the fields. */
export function useRoleEditor(props: {
  open: boolean;
  role: RoleView | null;
  roles: RoleView[];
  menus: MenuView[];
  onClose: () => void;
  onSaved: () => void;
}) {
  const { message } = AntApp.useApp();
  const writeFailure = useLocalWriteFailure(useReporter(), 'org-role-write');
  const [form] = Form.useForm<EditorValues>();
  const [saving, setSaving] = useState(false);
  const [template, setTemplate] = useState<string | null>(null);
  // Stored actions that no old menu required, plus actions the operator adds by hand. Menu-derived
  // actions stay with their menu; everything already granted survives until the operator removes it.
  const [manualActions, setManualActions] = useState<Set<string>>(new Set());
  // The same four fields the form owns are compared with the role that opened it. A change back to the
  // stored value is not dirty again, and a new role starts from empty rather than from whichever role
  // happened to be open before.
  const watched = Form.useWatch([], form);
  const dirty =
    props.open &&
    (form.isFieldsTouched() ||
      JSON.stringify(snapshot(watched)) !==
        JSON.stringify(
          snapshot({
            slug: props.role?.slug ?? '',
            menus: props.role?.menus ?? [],
            actions: props.role?.actions ?? [],
            template: '',
          }),
        ));
  const requestClose = useDirtyClose(dirty, props.onClose);

  const menuByCode = new Map(props.menus.map((menu) => [menu.code, menu]));

  useEffect(() => {
    if (!props.open) {
      return;
    }
    if (props.role !== null) {
      const oldRequired = new Set(
        props.role.menus
          .map((code) => props.menus.find((menu) => menu.code === code)?.actionCode ?? null)
          .filter((code): code is string => code !== null),
      );
      setManualActions(new Set(props.role.actions.filter((action) => !oldRequired.has(action))));
      form.setFieldsValue({
        slug: props.role.slug,
        menus: props.role.menus,
        actions: props.role.actions,
        template: '',
      });
      setTemplate(null);
      return;
    }
    // No template is preselected: the template decides the new role's data scope, and a silent default
    // would hand the role whatever range happens to sort first. The operator picks one explicitly.
    setManualActions(new Set());
    form.setFieldsValue({ slug: '', menus: [], actions: [], template: undefined });
    setTemplate(null);
  }, [form, props.open, props.role, props.roles, props.menus]);

  /** The actions the currently selected menus carry; these belong to the menus, never to the operator's hand. */
  const requiredOfMenus = (menus: string[]): Set<string> =>
    new Set(
      menus
        .map((code) => menuByCode.get(code)?.actionCode ?? null)
        .filter((code): code is string => code !== null),
    );

  /** Selecting a button's menu must carry the action the backend requires with it. */
  const onMenusChange = (next: string[]) => {
    // The menus contribute their own required actions; everything else in the field is what the operator
    // ticked by hand and survives the switch. A menu-derived action is never treated as hand-ticked, so
    // deselecting its menu still drops it.
    form.setFieldsValue({
      menus: next,
      actions: mergedRoleActions(requiredOfMenus(next), manualActions),
    });
  };

  const chosenTemplate =
    props.role ?? props.roles.find((role) => role.id === (template ?? '')) ?? null;

  const pageOptions = props.menus
    .filter((menu) => menu.kind === 'PAGE')
    .map((menu) => ({
      value: menu.code,
      label: `${rolePageLabel(menu.code)} · ${menu.code}`,
    }));
  const buttonOptions = props.menus
    .filter((menu) => menu.kind !== 'PAGE')
    .map((menu) => ({
      value: menu.code,
      label: menu.actionCode === null ? menu.code : `${menu.code} → ${menu.actionCode}`,
    }));
  const actionOptions = Array.from(
    new Set([
      ...props.roles.flatMap((role) => role.actions),
      ...(props.role?.actions ?? []),
      ...props.menus.map((menu) => menu.actionCode).filter((code): code is string => code !== null),
    ]),
  )
    .sort()
    .map((code) => ({ value: code, label: code }));

  const submit = async (values: EditorValues) => {
    const required = values.menus
      .map((code) => menuByCode.get(code)?.actionCode ?? null)
      .filter((code): code is string => code !== null);
    const mergedActions = mergedRoleActions(required, values.actions);
    const templateRole = props.role ?? props.roles.find((role) => role.id === values.template);
    if (templateRole === undefined) {
      return;
    }
    setSaving(true);
    const answer = props.role
      ? await updateRole(props.role.id, {
          nameKey: props.role.nameKey,
          actions: mergedActions,
          menus: values.menus,
          scopes: scopeBodies(props.role),
          expectedVersion: props.role.version,
        })
      : await createRole({
          slug: values.slug,
          nameKey: `role.custom.${values.slug}`,
          actions: mergedActions,
          menus: values.menus,
          scopes: scopeBodies(templateRole),
        });
    setSaving(false);
    if (isFailure(answer)) {
      writeFailure.note(answer);
      return;
    }
    writeFailure.note(null);
    message.success(t('org.roles.editor.saved'));
    props.onSaved();
  };

  return {
    form,
    saving,
    writeFailure,
    requestClose,
    template,
    setTemplate,
    setManualActions,
    requiredOfMenus,
    onMenusChange,
    chosenTemplate,
    pageOptions,
    buttonOptions,
    actionOptions,
    submit,
  };
}

export type RoleEditorModel = ReturnType<typeof useRoleEditor>;
