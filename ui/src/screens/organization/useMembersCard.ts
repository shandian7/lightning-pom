// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useMemo, useState } from 'react';
import { Form } from 'antd';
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
import { useReport } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import type { MemberGrantValues } from './MemberGrantCard';
import { memberColumns } from './memberColumns';

/** State, reads and write actions of the tenant member roster. */
export function useMembersCard(epoch: number) {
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
  // Role assignment is one modal transaction: its target, selectable roles, checked ids and busy flag move
  // together, so they live in one state object instead of four independently settable atoms.
  const [role, setRole] = useState<{
    target: Member | null;
    options: RoleView[];
    selected: string[];
    busy: boolean;
  }>({ target: null, options: [], selected: [], busy: false });
  const [paging, setPaging] = useState({ pageNo: 1, pageSize: DEFAULT_PAGE_SIZE });

  const setRoleTarget = useCallback((target: Member | null) => {
    setRole((current) => ({ ...current, target }));
  }, []);
  const setSelectedRoleIds = useCallback((selected: string[]) => {
    setRole((current) => ({ ...current, selected }));
  }, []);
  const setPageNo = useCallback((pageNo: number) => {
    setPaging((current) => ({ ...current, pageNo }));
  }, []);
  const setPageSize = useCallback((pageSize: number) => {
    setPaging((current) => ({ ...current, pageSize }));
  }, []);

  const reload = useCallback(async () => {
    setLoading(true);
    // Two reads, two local slots: a 403 on the chain-derived former list must not erase a readable roster,
    // and a readable former list must not erase a refused roster. Only session-level refusals reach the
    // shell, which owns sign-out and reconnect.
    const [roster, removed] = await Promise.all([
      listMembers(paging.pageNo, paging.pageSize),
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
  }, [onReadFailure, paging]);

  // The tenant epoch is the trigger, not an input: reload() reads the current rows itself, and a switch must
  // refetch even when the callback identity holds.
  useEffect(() => {
    void reload();
  }, [reload, epoch]);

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
      setRole((current) => ({ ...current, target: member, busy: true }));
      const [roles, current] = await Promise.all([listRoles(), readMemberRoles(member.id)]);
      if (isFailure(roles)) {
        onWrite(roles);
        setRole((state) => ({ ...state, target: null, busy: false }));
        return;
      }
      if (isFailure(current)) {
        onWrite(current);
        setRole((state) => ({ ...state, target: null, busy: false }));
        return;
      }
      setRole({ target: member, options: roles, selected: current.roleIds, busy: false });
    },
    [onWrite],
  );

  const saveRoles = useCallback(async () => {
    const target = role.target;
    if (target === null) {
      return;
    }
    setRole((current) => ({ ...current, busy: true }));
    const answer = await assignMemberRoles(target.id, role.selected);
    setRole((current) => ({ ...current, busy: false }));
    if (answer !== true) {
      onWrite(answer);
      return;
    }
    onWrite(null);
    setNotice(t('org.members.rolesSaved'));
    setRole((current) => ({ ...current, target: null }));
    void reload();
  }, [onWrite, reload, role]);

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
        roleBusy: role.busy,
        roleTargetId: role.target?.id ?? null,
        act,
        onOpenRoles: (row) => void openRoles(row),
        onResetPassword: setResetTarget,
        onUnbindOidc: setUnbindTarget,
      }),
    [acting, role.busy, role.target?.id, act, openRoles, setResetTarget, setUnbindTarget],
  );

  return {
    members,
    former,
    readFailures,
    loading,
    acting,
    notice,
    setNotice,
    writeFailure,
    setWriteFailure,
    grantForm,
    resetTarget,
    setResetTarget,
    unbindTarget,
    setUnbindTarget,
    roleTarget: role.target,
    setRoleTarget,
    roleBusy: role.busy,
    roleOptions: role.options,
    selectedRoleIds: role.selected,
    setSelectedRoleIds,
    reload,
    onGrant,
    saveRoles,
    onReset,
    onUnbind,
    columns,
    setPageNo,
    setPageSize,
  };
}
