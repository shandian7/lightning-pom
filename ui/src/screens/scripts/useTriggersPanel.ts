// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Form } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import {
  createScriptTrigger,
  isFailure,
  isScriptFailure,
  listAgents,
  listScriptTriggers,
  revokeScriptTrigger,
  type Agent,
  type Failure,
  type Page,
  type ScriptTriggerView,
  type ScriptView,
} from '../../api/api';
import { useReport, useReporter } from '../../components/FailureReporter';
import { useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { parseVariables, type TriggerForm } from './triggerModel';

/** The trigger panel's reads, minting form and revoke action; the panel renders the alerts, table and form. */
export function useTriggersPanel(script: ScriptView) {
  const onRead = useReport('script-triggers');
  // Minting and revoking a door are writes, but their refusals belong beside this panel; the shared hook
  // still escalates session-level failures to the shell.
  const writeFailure = useLocalWriteFailure(useReporter(), 'script-trigger-write');
  const [rows, setRows] = useState<Page<ScriptTriggerView> | null>(null);
  const [agents, setAgents] = useState<Agent[]>([]);
  const [readFailures, setReadFailures] = useState<{ triggers?: Failure; agents?: Failure }>({});
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState<string | null>(null);
  const [minted, setMinted] = useState<{ name: string; token: string } | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [form] = Form.useForm<TriggerForm>();

  const reload = useCallback(async () => {
    setLoading(true);
    const [triggerAnswer, agentAnswer] = await Promise.all([
      listScriptTriggers(script.id),
      listAgents(1, 200),
    ]);
    const failures: { triggers?: Failure; agents?: Failure } = {};
    if (isFailure(triggerAnswer)) {
      failures.triggers = triggerAnswer;
    } else {
      setRows(triggerAnswer);
    }
    if (isFailure(agentAnswer)) {
      failures.agents = agentAnswer;
    } else {
      setAgents(agentAnswer.records.filter((agent) => agent.revokedAtEpochMillis === null));
    }
    setReadFailures(failures);
    // The doors and the machine picker keep their refusals here; only a shell decision goes further.
    onRead(escalatedFailure(Object.values(failures)));
    setLoading(false);
  }, [onRead, script.id]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const onCreate = useCallback(
    async (values: TriggerForm) => {
      let variables: Record<string, string>;
      try {
        variables = parseVariables(values.variables ?? '');
      } catch (bad) {
        setFormError((bad as Error).message);
        return;
      }
      // A typo used to become `null` through JSON and quietly mint a trigger that never expires; the
      // operator's intent (an expiry) and the stored fact (none) diverged with no error anywhere.
      let expiresAtEpochMillis: number | undefined;
      if (values.expiresAt !== undefined && values.expiresAt.trim() !== '') {
        const ms = new Date(values.expiresAt).getTime();
        if (!Number.isFinite(ms)) {
          setFormError(t('scripts.triggers.expiresBad'));
          return;
        }
        expiresAtEpochMillis = ms;
      }
      setFormError(null);
      setBusy('create');
      const answer = await createScriptTrigger(script.id, {
        name: values.name,
        agentId: values.agentId,
        variables,
        ...(values.minIntervalSeconds === undefined
          ? {}
          : { minIntervalSeconds: values.minIntervalSeconds }),
        ...(expiresAtEpochMillis === undefined ? {} : { expiresAtEpochMillis }),
      });
      setBusy(null);
      if (isScriptFailure(answer)) {
        writeFailure.note(answer);
        return;
      }
      writeFailure.note(null);
      setMinted({ name: answer.trigger.name, token: answer.token });
      setNotice(t('scripts.triggers.created', { name: answer.trigger.name }));
      form.resetFields();
      void reload();
    },
    [form, writeFailure.note, script.id, reload],
  );

  const onRevoke = useCallback(
    async (trigger: ScriptTriggerView) => {
      setBusy(`revoke:${trigger.id}`);
      const answer = await revokeScriptTrigger(script.id, trigger.id);
      setBusy(null);
      if (isScriptFailure(answer)) {
        writeFailure.note(answer);
        return;
      }
      writeFailure.note(null);
      setNotice(
        t(answer.revoked ? 'scripts.triggers.revoked' : 'scripts.triggers.alreadyRevoked', {
          name: trigger.name,
        }),
      );
      void reload();
    },
    [writeFailure.note, script.id, reload],
  );

  return {
    rows,
    agents,
    readFailures,
    loading,
    busy,
    minted,
    setMinted,
    notice,
    setNotice,
    formError,
    setFormError,
    form,
    writeFailure,
    reload,
    onCreate,
    onRevoke,
  };
}

export type TriggersPanelModel = ReturnType<typeof useTriggersPanel>;
