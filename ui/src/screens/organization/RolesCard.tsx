import { PlusOutlined, ReloadOutlined, SafetyCertificateOutlined } from '@ant-design/icons';
import { Button, Card, Flex, Grid, Popconfirm, Space, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  deleteRole,
  isFailure,
  listMenus,
  listRoles,
  type Failure,
  type MenuView,
  type RoleView,
} from '../../api/api';
import { t } from '../../i18n/i18n';
import { usePermissions } from '../../permissions/PermissionProvider';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { ReadableTable } from '../../components/ReadableTable';
import { RoleEditor } from './RoleEditor';
import { rolePageLabel } from './roleLabels';

/**
 * The reader the backend's menu catalog never had. A role is listed with the menus and actions it grants;
 * expanding the row is the "why can this person see that" answer. Writes use the same role CRUD the server
 * already exposes; built-in roles stay read-only, custom ones get the editor.
 */
export function RolesCard(props: { report: Reporter }) {
  const onReadFailure = props.report('org-roles');
  const onWrite = props.report('org-role-write');
  const permissions = usePermissions();
  const canWrite = permissions.can('MANAGE_MEMBERSHIP');
  const narrow = Grid.useBreakpoint().md === false;
  const [roles, setRoles] = useState<RoleView[] | null>(null);
  const [menus, setMenus] = useState<MenuView[]>([]);
  const [readFailures, setReadFailures] = useState<{ roles?: Failure; menus?: Failure }>({});
  const [loading, setLoading] = useState(true);
  const [deleting, setDeleting] = useState<string | null>(null);
  const [editor, setEditor] = useState<{ open: boolean; role: RoleView | null }>({
    open: false,
    role: null,
  });

  const reload = useCallback(async () => {
    setLoading(true);
    const [rolesAnswer, menusAnswer] = await Promise.all([listRoles(), listMenus()]);
    setLoading(false);
    const failures: { roles?: Failure; menus?: Failure } = {};
    if (isFailure(rolesAnswer)) {
      failures.roles = rolesAnswer;
    } else {
      setRoles(rolesAnswer);
    }
    if (isFailure(menusAnswer)) {
      failures.menus = menusAnswer;
    } else {
      setMenus(menusAnswer);
    }
    setReadFailures(failures);
    onReadFailure(escalatedFailure(Object.values(failures)));
  }, [onReadFailure]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const remove = useCallback(
    async (role: RoleView) => {
      setDeleting(role.id);
      const answer = await deleteRole(role.id);
      setDeleting(null);
      if (answer !== true) {
        onWrite(answer);
        return;
      }
      onWrite(null);
      void reload();
    },
    [onWrite, reload],
  );

  const desktopColumns: NonNullable<TableProps<RoleView>['columns']> = useMemo(
    () => [
      {
        title: t('org.roles.kind'),
        dataIndex: 'builtin',
        key: 'builtin',
        width: 100,
        render: (builtin: boolean) =>
          builtin ? (
            <Tag>{t('org.roles.builtin')}</Tag>
          ) : (
            <Tag color="blue">{t('org.roles.custom')}</Tag>
          ),
      },
      {
        title: t('org.roles.menus'),
        dataIndex: 'menus',
        key: 'menus',
        render: (value: string[]) => t('org.roles.count', { count: value.length }),
      },
      {
        title: t('org.roles.actions'),
        dataIndex: 'actions',
        key: 'actions',
        render: (value: string[]) => t('org.roles.count', { count: value.length }),
      },
    ],
    [t],
  );

  const columns: NonNullable<TableProps<RoleView>['columns']> = useMemo(
    () => [
      {
        title: t('org.roles.slug'),
        dataIndex: 'slug',
        key: 'slug',
        render: (value: string, role: RoleView) => (
          <Flex vertical gap={2}>
            <Typography.Text strong>{value}</Typography.Text>
            {narrow ? (
              <Space size={6} wrap>
                {role.builtin ? (
                  <Tag>{t('org.roles.builtin')}</Tag>
                ) : (
                  <Tag color="blue">{t('org.roles.custom')}</Tag>
                )}
                <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
                  {t('org.roles.menus')} {role.menus.length} · {t('org.roles.actions')}{' '}
                  {role.actions.length}
                </Typography.Text>
              </Space>
            ) : null}
          </Flex>
        ),
      },
      ...(narrow ? [] : desktopColumns),
      {
        title: t('common.actions'),
        key: 'write',
        width: narrow ? 112 : 160,
        render: (_: unknown, role: RoleView) =>
          role.builtin || !canWrite ? (
            <Typography.Text type="secondary">—</Typography.Text>
          ) : (
            <Space size={4}>
              <Button size="small" onClick={() => setEditor({ open: true, role })}>
                {t('org.roles.edit')}
              </Button>
              <Popconfirm
                title={t('org.roles.deleteTitle', { slug: role.slug })}
                description={t('org.roles.deleteBody')}
                okText={t('org.roles.deleteOk')}
                cancelText={t('common.rethink')}
                onConfirm={() => void remove(role)}
              >
                <Button size="small" danger loading={deleting === role.id}>
                  {t('org.roles.delete')}
                </Button>
              </Popconfirm>
            </Space>
          ),
      },
    ],
    [t, narrow, desktopColumns, canWrite, remove, deleting],
  );

  return (
    <>
      <Card
        title={
          <Space size={8}>
            <SafetyCertificateOutlined />
            {t('org.roles.title')}
          </Space>
        }
        extra={
          <Space size={8} wrap>
            <Button
              size="small"
              icon={<ReloadOutlined />}
              loading={loading}
              onClick={() => void reload()}
            >
              {t('common.refresh')}
            </Button>
            {canWrite ? (
              <Button
                size="small"
                type="primary"
                icon={<PlusOutlined />}
                onClick={() => setEditor({ open: true, role: null })}
              >
                {t('org.roles.new')}
              </Button>
            ) : null}
          </Space>
        }
      >
        <Flex vertical gap={12}>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-0)' }}>
            {t('org.roles.explainer')}
          </Typography.Paragraph>
          <InlineFailures
            failures={[readFailures.roles, readFailures.menus]}
            onRetry={() => void reload()}
          />
          <ReadableTable<RoleView>
            tableId="org-roles"
            rowKey="id"
            size="small"
            pagination={false}
            loading={loading}
            columns={columns}
            reading={roles}
            unreadText={t('org.roles.unread')}
            emptyText={t('org.roles.empty')}
            expandable={{
              expandedRowRender: (role) => <RoleGrants role={role} menus={menus} />,
            }}
          />
        </Flex>
      </Card>
      <RoleEditor
        open={editor.open}
        role={editor.role}
        roles={roles ?? []}
        menus={menus}
        onClose={() => setEditor({ open: false, role: null })}
        onSaved={() => {
          setEditor({ open: false, role: null });
          void reload();
        }}
        report={props.report}
      />
    </>
  );
}

function RoleGrants(props: { role: RoleView; menus: MenuView[] }) {
  const byCode = new Map(props.menus.map((menu) => [menu.code, menu]));
  const pages = props.role.menus.filter((code) => byCode.get(code)?.kind === 'PAGE');
  const buttons = props.role.menus.filter((code) => byCode.get(code)?.kind !== 'PAGE');
  return (
    <Flex vertical gap={10}>
      <div>
        <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
          {t('org.roles.menus')}
        </Typography.Text>
        <Space size={[4, 4]} wrap style={{ marginTop: 'var(--lp-space-1)' }}>
          {pages.map((code) => (
            <Tag key={code}>{rolePageLabel(code)}</Tag>
          ))}
          {buttons.map((code) => (
            <Tag key={code} variant="filled">
              {code}
              {byCode.get(code)?.actionCode ? ` → ${byCode.get(code)?.actionCode}` : ''}
            </Tag>
          ))}
        </Space>
      </div>
      <div>
        <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
          {t('org.roles.actions')}
        </Typography.Text>
        <Space size={[4, 4]} wrap style={{ marginTop: 'var(--lp-space-1)' }}>
          {props.role.actions.map((code) => (
            <Tag key={code} variant="filled">
              {code}
            </Tag>
          ))}
        </Space>
      </div>
      <div>
        <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
          {t('org.roles.scopes')}
        </Typography.Text>
        <Space size={[4, 4]} wrap style={{ marginTop: 'var(--lp-space-1)' }}>
          {Object.entries(props.role.scopes).map(([type, scope]) => (
            <Tag key={type}>
              {type} · {scope.kind}
              {scope.ids.length > 0 ? ` (${scope.ids.length})` : ''}
            </Tag>
          ))}
        </Space>
      </div>
    </Flex>
  );
}
