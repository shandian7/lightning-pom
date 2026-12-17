import { ReloadOutlined, TeamOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Form, Space, Typography } from 'antd';
import { ReadableTable } from '../../components/ReadableTable';
import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  assignMemberRoles,
  grantMembership,
  isFailure,
  listFormerMembers,
  listMembers,
  listRoles,
  readMemberRoles,
  resetMemberPassword,
  unbindMemberOidc,
  type Failure,
  type FormerMembers,
  type Member,
  type MembershipGrant,
  type Page,
  type RoleView,
} from '../../api/api';
import { PageBar } from '../../components/PageBar';
import { FailureAlert } from '../../components/FailureAlert';
import { useReport } from '../../components/FailureReporter';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure, shouldEscalate } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { FormerMembersCard } from './FormerMembersCard';
import { MemberGrantCard, type MemberGrantValues } from './MemberGrantCard';
import { ResetPasswordModal, RolesModal, UnbindOidcModal } from './MemberModals';
import { memberColumns } from './memberColumns';

/**
 * The tenant's member roster: the members table with its writes, the grant form, the departed members,
 * and the three write dialogs. The views live in their own files (`MemberGrantCard`, `FormerMembersCard`,
 * `MemberModals`, `memberColumns`); what stays here is the state, the reads and the one `act` runner
 * every write goes through.
 */
export function MembersCard(props: { epoch: number }) {
  const onReadFailure = useReport('org-members');
  const onWrite = useReport('org-member-write');
  const [members, setMembers] = useState<Page<Member> | null>(null);
  const [former, setFormer] = useState<FormerMembers | null>(null);
  const [readFailures, setReadFailures] = useState<{
    members?: Failure;
    former?: Failure;
  }>({});
  const [loading, setLoading] = useState(true);
  const [acting, setActing] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  // A write's refusal belongs beside the row the operator acted on, not only in the shell's alert region
  // at the top of the page; session-level refusals still travel up through `escalatedFailure`.
  const [writeFailure, setWriteFailure] = useState<Failure | null>(null);
  const [grantForm] = Form.useForm<MemberGrantValues>();
  const [resetTarget, setResetTarget] = useState<Member | null>(null);
  const [unbindTarget, setUnbindTarget] = useState<Member | null>(null);
  const [roleTarget, setRoleTarget] = useState<Member | null>(null);
  const [roleOptions, setRoleOptions] = useState<RoleView[]>([]);
  const [selectedRoleIds, setSelectedRoleIds] = useState<string[]>([]);
  const [roleBusy, setRoleBusy] = useState(false);
  const [pageNo, setPageNo] = useState(1);
  const [pageSize, setPageSize] = useState(DEFAULT_PAGE_SIZE);

  const reload = useCallback(async () => {
    setLoading(true);
    // Two reads, two local slots: a 403 on the chain-derived former list must not erase a readable roster,
    // and a readable former list must not erase a refused roster. Only session-level refusals reach the
    // shell, which owns sign-out and reconnect.
    const [roster, removed] = await Promise.all([
      listMembers(pageNo, pageSize),
      listFormerMembers(),
    ]);
    const failures: { members?: Failure; former?: Failure } = {};
    if (isFailure(roster)) {
      failures.members = roster;
    } else {
      setMembers(roster);
    }
    if (isFailure(removed)) {
      failures.former = removed;
    } else {
      setFormer(removed);
    }
    setReadFailures(failures);
    onReadFailure(escalatedFailure(Object.values(failures)));
    setLoading(false);
  }, [onReadFailure, pageNo, pageSize]);

  // The tenant epoch is the trigger, not an input: reload() reads the current rows itself, and a switch must
  // refetch even when the callback identity holds.
  useEffect(() => {
    void reload();
  }, [reload, props.epoch]);

  const act = useCallback(
    async (key: string, work: () => Promise<true | Failure>, done: string): Promise<boolean> => {
      setActing(key);
      const answer = await work();
      setActing(null);
      // A successful write is the literal `true`, not an object: narrowing this way keeps the Failure
      // branch typed without widening isFailure's parameter to primitives.
      if (answer !== true) {
        setWriteFailure(answer);
        onWrite(escalatedFailure([answer]));
        return false;
      }
      setWriteFailure(null);
      onWrite(null);
      setNotice(done);
      void reload();
      return true;
    },
    [onWrite, reload],
  );

  const onGrant = useCallback(
    async (values: MemberGrantValues) => {
      const target: MembershipGrant =
        values.mode === 'loginName'
          ? { loginName: (values.loginName ?? '').trim() }
          : { userId: (values.userId ?? '').trim() };
      await act('grant', () => grantMembership(target, values.roles), t('org.members.granted'));
    },
    [act],
  );

  const openRoles = useCallback(
    async (member: Member) => {
      setRoleTarget(member);
      setRoleBusy(true);
      const [roles, current] = await Promise.all([listRoles(), readMemberRoles(member.id)]);
      if (isFailure(roles)) {
        onWrite(roles);
        setRoleTarget(null);
        setRoleBusy(false);
        return;
      }
      if (isFailure(current)) {
        onWrite(current);
        setRoleTarget(null);
        setRoleBusy(false);
        return;
      }
      setRoleOptions(roles);
      setSelectedRoleIds(current.roleIds);
      setRoleBusy(false);
    },
    [onWrite],
  );

  const saveRoles = useCallback(async () => {
    const target = roleTarget;
    if (target === null) {
      return;
    }
    setRoleBusy(true);
    const answer = await assignMemberRoles(target.id, selectedRoleIds);
    setRoleBusy(false);
    if (answer !== true) {
      onWrite(answer);
      return;
    }
    onWrite(null);
    setNotice(t('org.members.rolesSaved'));
    setRoleTarget(null);
    void reload();
  }, [onWrite, reload, roleTarget, selectedRoleIds]);

  const onReset = useCallback(
    async (values: { password: string }) => {
      const target = resetTarget;
      if (target === null) {
        return;
      }
      await act(
        `reset:${target.id}`,
        () => resetMemberPassword(target.id, values.password),
        t('org.members.resetDone'),
      );
      setResetTarget(null);
    },
    [act, resetTarget],
  );

  const onUnbind = useCallback(
    async (values: { issuer: string }) => {
      const target = unbindTarget;
      if (target === null) {
        return;
      }
      const ok = await act(
        `oidc:${target.id}`,
        () => unbindMemberOidc(target.id, values.issuer.trim()),
        t('org.members.oidcUnbindDone'),
      );
      // A refused unbind keeps the form open: the likely refusal is a mistyped issuer (400), and the
      // operator corrects it here rather than typing the whole URL again.
      if (ok) {
        setUnbindTarget(null);
      }
    },
    [act, unbindTarget],
  );

  const columns = useMemo(
    () =>
      memberColumns({
        acting,
        roleBusy,
        roleTargetId: roleTarget?.id ?? null,
        act,
        onOpenRoles: (row) => void openRoles(row),
        onResetPassword: setResetTarget,
        onUnbindOidc: setUnbindTarget,
      }),
    [acting, roleBusy, roleTarget?.id, act, openRoles, setResetTarget, setUnbindTarget],
  );

  return (
    <Card
      title={
        <Space size={8}>
          <TeamOutlined />
          {t('org.members.title')}
        </Space>
      }
      extra={
        <Button
          size="small"
          icon={<ReloadOutlined />}
          loading={loading}
          onClick={() => void reload()}
        >
          {t('common.refresh')}
        </Button>
      }
    >
      <Typography.Paragraph type="secondary">{t('org.members.ownerOnly')}</Typography.Paragraph>
      {notice !== null ? (
        <Alert
          type="success"
          showIcon
          closable
          title={notice}
          style={{ marginBottom: 'var(--lp-space-3)' }}
          onClose={() => setNotice(null)}
        />
      ) : null}
      {writeFailure !== null && !shouldEscalate(writeFailure) ? (
        <div style={{ marginBottom: 'var(--lp-space-3)' }}>
          <FailureAlert failure={writeFailure} onClose={() => setWriteFailure(null)} />
        </div>
      ) : null}
      <InlineFailures failures={[readFailures.members]} onRetry={() => void reload()} />
      <ReadableTable
        tableId="org-members"
        rowKey="id"
        size="small"
        pagination={false}
        loading={loading}
        scroll={{ x: 'max-content' }}
        columns={columns}
        reading={members?.records ?? null}
        unreadText={t('org.members.unread')}
        emptyText={t('org.noMembers')}
        toolbarExtra={
          <PageBar
            page={members}
            marginTop={0}
            onChange={(current, size) => {
              setPageNo(current);
              setPageSize(size);
            }}
          />
        }
      />

      <MemberGrantCard form={grantForm} acting={acting} former={former} onGrant={onGrant} />

      <InlineFailures failures={[readFailures.former]} onRetry={() => void reload()} />
      <FormerMembersCard
        former={former}
        onFill={(row) =>
          grantForm.setFieldsValue({
            mode: 'userId',
            userId: row.id,
            loginName: undefined,
            roles: ['OBSERVER'],
          })
        }
      />

      <ResetPasswordModal
        target={resetTarget}
        acting={acting}
        onSubmit={(values) => void onReset(values)}
        onClose={() => setResetTarget(null)}
      />
      <UnbindOidcModal
        target={unbindTarget}
        acting={acting}
        onSubmit={(values) => void onUnbind(values)}
        onClose={() => setUnbindTarget(null)}
      />
      <RolesModal
        target={roleTarget}
        busy={roleBusy}
        options={roleOptions}
        selected={selectedRoleIds}
        onSelected={setSelectedRoleIds}
        onSave={() => void saveRoles()}
        onClose={() => setRoleTarget(null)}
      />
    </Card>
  );
}
