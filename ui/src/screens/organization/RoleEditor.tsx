import { App as AntApp, Button, Drawer, Form, Input, Select, Space, Tag, Typography } from 'antd';
import { useEffect, useState } from 'react';
import {
  createRole,
  isFailure,
  updateRole,
  type MenuView,
  type RoleScopeBody,
  type RoleView,
} from '../../api/api';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { t } from '../../i18n/i18n';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import type { Reporter } from '../../components/FailureAlert';
import { rolePageLabel } from './roleLabels';

const SLUG_PATTERN = /^[a-z0-9][a-z0-9-]{0,63}$/;

type EditorValues = {
  slug: string;
  menus: string[];
  actions: string[];
  template: string;
};

function snapshot(values: Partial<EditorValues> | undefined): EditorValues {
  return {
    slug: values?.slug ?? '',
    menus: values?.menus ?? [],
    actions: values?.actions ?? [],
    template: values?.template ?? '',
  };
}

function scopeBodies(role: RoleView): RoleScopeBody[] {
  return Object.entries(role.scopes).map(([resourceType, scope]) => ({
    resourceType,
    kind: scope.kind,
    ids: scope.ids,
  }));
}

/**
 * The actions a role carries: everything its selected menus require, plus the actions the operator ticked
 * by hand. Kept as a named function so the rule - hand-picked survives a menu switch, menu-derived goes
 * with its menu - is stated once and testable without driving the antd multi-select.
 */
export function mergedRoleActions(required: Iterable<string>, manual: Iterable<string>): string[] {
  return Array.from(new Set([...manual, ...required]));
}

/**
 * A multiple select inside a form item: the item injects its own `value`/`onChange`, so the wrapper
 * forwards those and then reports the change upward. Replacing the injected handler outright would leave
 * the form field out of step with what the operator picked.
 */
function MenusGate(props: {
  value?: string[];
  onChange?: (value: string[]) => void;
  options: { label: React.ReactNode; options: { value: string; label: string }[] }[];
  onPicked: (value: string[]) => void;
  ariaLabel: string;
}) {
  return (
    <Select
      aria-label={props.ariaLabel}
      mode="multiple"
      allowClear
      options={props.options}
      optionFilterProp="label"
      value={props.value}
      onChange={(next) => {
        props.onChange?.(next as string[]);
        props.onPicked(next as string[]);
      }}
    />
  );
}

/**
 * The actions multi-select, which additionally reports what the operator explicitly picked, keeping a
 * hand-toggled action from being dropped when the menus change underneath it.
 */
function ActionsGate(props: {
  value?: string[];
  onChange?: (value: string[]) => void;
  options: { value: string; label: string }[];
  onPick: (picked: Set<string>) => void;
  ariaLabel: string;
}) {
  return (
    <Select
      aria-label={props.ariaLabel}
      mode="multiple"
      allowClear
      options={props.options}
      optionFilterProp="label"
      value={props.value}
      onChange={(next) => {
        const picked = new Set(next as string[]);
        props.onChange?.(next as string[]);
        props.onPick(picked);
      }}
    />
  );
}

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
  report: Reporter;
}) {
  const { message } = AntApp.useApp();
  const writeFailure = useLocalWriteFailure(props.report, 'org-role-write');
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
      <Form form={form} layout="vertical" onFinish={submit} disabled={saving}>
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
              { label: t('org.roles.editor.menuPages'), options: pageOptions },
              { label: t('org.roles.editor.menuButtons'), options: buttonOptions },
            ].filter((group) => group.options.length > 0)}
            onPicked={onMenusChange}
          />
        </Form.Item>

        <Form.Item name="actions" label={t('org.roles.editor.actions')}>
          <ActionsGate
            ariaLabel={t('org.roles.editor.actions')}
            options={actionOptions}
            onPick={(picked) => {
              // The select reports its whole checked list, the menus' own actions included. Those are the
              // menus', not the operator's - subtracting them keeps one touch of this select from turning
              // a menu-derived action into a hand-picked exemption its menu switch could never drop.
              const required = requiredOfMenus(form.getFieldValue('menus'));
              setManualActions(new Set([...picked].filter((code) => !required.has(code))));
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
              onChange={(value: string) => setTemplate(value)}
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
