// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Form } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import {
  getScriptRun,
  isFailure,
  listAgents,
  runScript,
  type Agent,
  type CommandRun,
  type Failure,
  type ScriptView,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { secretRowsToRecord } from '../../components/SecretRefRows';
import { escalatedFailure } from '../../components/failurePolicy';
import { useRunPolling } from '../../hooks/useRunPolling';
import { t } from '../../i18n/i18n';
import { parsePairs, type RunForm } from './scriptRunModel';

/** The script run form's agents read, submit, local validation and result polling. */
export function useScriptRun(script: ScriptView, onRan: () => void) {
  const onAgentsFailure = useReport('script-agents');
  const onRunFailure = useReport('script-run');

  const [agents, setAgents] = useState<Agent[] | null>(null);
  const [agentsUnread, setAgentsUnread] = useState(false);
  const [agentsAttempt, setAgentsAttempt] = useState(0);
  const [readFailures, setReadFailures] = useState<{ agents?: Failure }>({});
  const [agentId, setAgentId] = useState<string | null>(null);
  const [executing, setExecuting] = useState(false);
  const [result, setResult] = useState<CommandRun | null>(null);
  const [form] = Form.useForm<RunForm>();

  useEffect(() => {
    let live = true;
    listAgents().then((answer) => {
      if (!live) {
        return;
      }
      if (isFailure(answer)) {
        setReadFailures({ agents: answer });
        setAgents([]);
        setAgentsUnread(true);
        onAgentsFailure(escalatedFailure([answer]));
        return;
      }
      setReadFailures({});
      onAgentsFailure(null);
      setAgents(answer.records);
      // No silent default: the first unreleased machine used to be picked for the operator, and submitting
      // the form ran the script on it. The target is a decision, so it starts as none.
      setAgentId(null);
    });
    return () => {
      live = false;
    };
  }, [onAgentsFailure, agentsAttempt]);

  const localFailure = useCallback(
    (key: 'scripts.badLine' | 'scripts.runNeedsAgent', detail?: string) => {
      onRunFailure({
        kind: 'unknown',
        code: null,
        message: { key },
        detail: detail === undefined ? { key: 'common.noRequestSent' } : { text: detail },
      });
    },
    [onRunFailure],
  );

  const pollRun = useRunPolling<CommandRun>({
    load: (runId, after) => getScriptRun(script.id, runId, after),
    onFailure: onRunFailure,
    onResult: setResult,
  });

  const onSubmit = useCallback(
    async (values: RunForm) => {
      if (agentId === null) {
        localFailure('scripts.runNeedsAgent');
        return;
      }
      form.setFields([{ name: 'variables', errors: [] }]);
      const variables = parsePairs(values.variables);
      if ('badLine' in variables) {
        // The bad pair is marked where it was typed: a global banner above the form leaves the operator
        // scanning two text areas to find the line the sentence is about.
        form.setFields([
          {
            name: 'variables',
            errors: [`${t('scripts.badLine')}：${variables.badLine}`],
          },
        ]);
        return;
      }
      const secretRefs = secretRowsToRecord(values.secretRefs ?? []);
      setExecuting(true);
      const answer = await runScript(script.id, {
        agentId,
        variables: Object.keys(variables.values).length > 0 ? variables.values : undefined,
        secretRefs: Object.keys(secretRefs).length > 0 ? secretRefs : undefined,
        timeoutMillis: values.timeoutMillis,
      });
      setExecuting(false);
      if (isFailure(answer)) {
        onRunFailure(answer);
        return;
      }
      onRunFailure(null);
      void pollRun(answer.runId);
      onRan();
    },
    [agentId, form, localFailure, onRunFailure, pollRun, onRan, script.id],
  );

  const retryAgents = () => setAgentsAttempt((value) => value + 1);

  return {
    agents,
    agentsUnread,
    readFailures,
    agentId,
    setAgentId,
    executing,
    result,
    form,
    retryAgents,
    onSubmit,
  };
}

export type ScriptRunModel = ReturnType<typeof useScriptRun>;
