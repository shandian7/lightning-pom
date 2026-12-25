// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useState } from 'react';
import {
  isFailure,
  listPipelineTriggers,
  type Failure,
  type PipelineTriggerConfiguration,
  type PipelineTriggerView,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';
import { useReadFailure } from '../../hooks/useReadFailure';

/** The pipeline trigger tab's reads, cron/hook form state and save mutations. */
export function usePipelineTriggers(definitionId: string) {
  const onReadFailure = useReport('pipeline-triggers-read');
  const onWriteFailure = useReport('pipeline-triggers-write');
  const [readFailure, setReadFailure] = useReadFailure();
  const [triggers, setTriggers] = useState<PipelineTriggerView[]>([]);
  const [cronExpression, setCronExpression] = useState('*/5 * * * *');
  const [timezone, setTimezone] = useState(
    () => Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC',
  );
  const [cronEnabled, setCronEnabled] = useState(true);
  const [cronInterval, setCronInterval] = useState(0);
  const [hookEnabled, setHookEnabled] = useState(true);
  const [hookInterval, setHookInterval] = useState(0);
  const [secret, setSecret] = useState<string | null>(null);
  const [secretCopied, setSecretCopied] = useState(false);
  const [cronError, setCronError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const reload = useCallback(async () => {
    const answer = await listPipelineTriggers(definitionId);
    if (isFailure(answer)) {
      setReadFailure(answer);
      onReadFailure(escalatedFailure([answer]));
      return;
    }
    setReadFailure(null);
    setTriggers(answer);
    const cron = answer.find((trigger) => trigger.kind === 'CRON');
    const hook = answer.find((trigger) => trigger.kind === 'HOOK');
    if (cron) {
      setCronExpression(cron.cronExpression ?? '');
      setTimezone(cron.timezone ?? 'UTC');
      setCronEnabled(cron.enabled);
      setCronInterval(cron.minIntervalSeconds);
    }
    if (hook) {
      setHookEnabled(hook.enabled);
      setHookInterval(hook.minIntervalSeconds);
    }
    onReadFailure(null);
  }, [definitionId, onReadFailure, setReadFailure]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const run = async (work: () => Promise<PipelineTriggerConfiguration | true | Failure>) => {
    setBusy(true);
    const answer = await work();
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    if (typeof answer === 'object' && answer.secret) {
      setSecret(answer.secret);
      setSecretCopied(false);
    }
    await reload();
  };

  return {
    definitionId,
    readFailure,
    triggers,
    cronExpression,
    setCronExpression,
    timezone,
    setTimezone,
    cronEnabled,
    setCronEnabled,
    cronInterval,
    setCronInterval,
    hookEnabled,
    setHookEnabled,
    hookInterval,
    setHookInterval,
    secret,
    setSecret,
    secretCopied,
    setSecretCopied,
    cronError,
    setCronError,
    busy,
    reload,
    run,
  };
}

export type PipelineTriggersModel = ReturnType<typeof usePipelineTriggers>;
