// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Form } from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  isFailure,
  listAgents,
  listScripts,
  startBuildRelease,
  viewBuildRelease,
  type Agent,
  type BuildReleaseView,
  type Failure,
  type ScriptView,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import type { ReleaseTargetForm } from './ReleaseFormBody';
import {
  LAST_FORM_KEY,
  RECENT_TARGETS_KEY,
  RELEASE_POLL_MILLIS,
  mergeRecent,
  readStored,
  releaseFormValues,
  releaseRequestOf,
  store,
  withoutReleaseFailure,
  type RecentTarget,
  type ReleaseForm,
  type ReleasePrefill,
  type ReleaseReadFailures,
} from './releaseModalModel';

/** The release modal's catalogue reads, remembered targets, submit and batch polling. */
export function useReleaseModal(configId: string, runId: string, initial?: ReleasePrefill) {
  const onReadFailure = useReport('build-release-read');
  const onWriteFailure = useReport('build-release');

  const [readFailures, setReadFailures] = useState<ReleaseReadFailures>({});
  const [readEpoch, setReadEpoch] = useState(0);
  const [agents, setAgents] = useState<Agent[]>([]);
  const [scripts, setScripts] = useState<ScriptView[]>([]);
  const [recent, setRecent] = useState<RecentTarget[]>([]);
  const [releaseId, setReleaseId] = useState<string | null>(null);
  const releaseIdRef = useRef<string | null>(null);
  releaseIdRef.current = releaseId;
  const [release, setRelease] = useState<BuildReleaseView | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [duplicateError, setDuplicateError] = useState<string | null>(null);
  const [form] = Form.useForm<ReleaseForm>();

  const agentName = useCallback(
    (id: string) => agents.find((agent) => agent.id === id)?.name ?? id,
    [agents],
  );

  useEffect(() => {
    let live = true;
    Promise.all([listAgents(), listScripts()]).then(([agentAnswer, scriptAnswer]) => {
      if (!live) {
        return;
      }
      const failures: { agents?: Failure; scripts?: Failure } = {};
      if (isFailure(agentAnswer)) {
        failures.agents = agentAnswer;
      }
      if (isFailure(scriptAnswer)) {
        failures.scripts = scriptAnswer;
      }
      setReadFailures((current) => {
        const next = { ...current };
        for (const key of ['agents', 'scripts'] as const) {
          if (failures[key] === undefined) {
            delete next[key];
          } else {
            next[key] = failures[key];
          }
        }
        return next;
      });
      onReadFailure(escalatedFailure(Object.values(failures)));
      if (isFailure(agentAnswer)) {
        return;
      }
      const targets = agentAnswer.records.filter((agent) => agent.revokedAtEpochMillis === null);
      setAgents(targets);
      const stored = readStored<ReleaseForm>(LAST_FORM_KEY);
      const remembered = (initial?.targets ?? stored?.targets ?? []).filter((target) =>
        targets.some((agent) => agent.id === target.targetAgentId),
      );
      form.setFieldsValue(releaseFormValues(remembered, targets[0]?.id, initial, stored));
      setRecent(readStored<RecentTarget[]>(RECENT_TARGETS_KEY) ?? []);
      if (!isFailure(scriptAnswer)) {
        setScripts(scriptAnswer.records);
      }
    });
    return () => {
      live = false;
    };
  }, [form, onReadFailure, initial, readEpoch]);

  const read = useCallback(
    async (id: string): Promise<BuildReleaseView | null> => {
      const answer = await viewBuildRelease(configId, runId, id);
      if (releaseIdRef.current !== id) {
        return null;
      }
      if (isFailure(answer)) {
        setReadFailures((current) => ({ ...current, release: answer }));
        onReadFailure(escalatedFailure([answer]));
        return null;
      }
      setReadFailures((current) => withoutReleaseFailure(current, 'release'));
      onReadFailure(null);
      setRelease(answer);
      return answer;
    },
    [onReadFailure, configId, runId],
  );

  const retryReads = useCallback(() => {
    setReadEpoch((value) => value + 1);
    if (releaseIdRef.current !== null) {
      void read(releaseIdRef.current);
    }
  }, [read]);

  useEffect(() => {
    if (releaseId === null) {
      return undefined;
    }
    let timer: ReturnType<typeof setInterval> | undefined;
    let reading = false;
    let cancelled = false;
    const clearTimer = () => {
      if (timer !== undefined) {
        clearInterval(timer);
        timer = undefined;
      }
    };
    const poll = () => {
      if (cancelled || reading || document.visibilityState !== 'visible') {
        return;
      }
      reading = true;
      void read(releaseId)
        .then((answer) => {
          // A settled batch has nothing left to report: stop asking rather than polling behind a finished
          // modal for as long as the operator leaves it open.
          if (!cancelled && answer !== null && answer.status !== 'RUNNING') {
            clearTimer();
          }
        })
        .finally(() => {
          reading = false;
        });
    };
    poll();
    timer = setInterval(poll, RELEASE_POLL_MILLIS);
    return () => {
      cancelled = true;
      clearTimer();
    };
  }, [read, releaseId]);

  const appendTarget = useCallback(
    (target: RecentTarget) => {
      const current = form.getFieldValue('targets') ?? [];
      const already = current.some(
        (row: ReleaseTargetForm) =>
          row.targetAgentId === target.targetAgentId &&
          row.rootId === target.rootId &&
          row.path === target.path,
      );
      if (already) {
        return;
      }
      form.setFieldsValue({
        targets: [
          ...current,
          {
            targetAgentId: target.targetAgentId,
            rootId: target.rootId,
            path: target.path,
          },
        ],
      });
    },
    [form],
  );

  const onSubmit = useCallback(
    async (values: ReleaseForm) => {
      const request = releaseRequestOf(values);
      if (request === null) {
        setDuplicateError(t('builds.release.duplicate'));
        return;
      }
      setDuplicateError(null);
      setSubmitting(true);
      const answer = await startBuildRelease(configId, runId, request);
      setSubmitting(false);
      if (isFailure(answer)) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      store(LAST_FORM_KEY, {
        targets: request.targets,
        preScriptId: request.preScriptId,
        postScriptId: request.postScriptId,
      });
      const used = request.targets.map<RecentTarget>((target) => ({
        targetAgentId: target.targetAgentId,
        agentName: agentName(target.targetAgentId),
        rootId: target.rootId,
        path: target.path,
      }));
      const trimmed = mergeRecent(used, recent);
      setRecent(trimmed);
      store(RECENT_TARGETS_KEY, trimmed);
      setReleaseId(answer.releaseId);
    },
    [agentName, onWriteFailure, configId, runId, recent],
  );

  return {
    readFailures,
    agents,
    scripts,
    recent,
    releaseId,
    release,
    submitting,
    duplicateError,
    form,
    agentName,
    retryReads,
    appendTarget,
    onSubmit,
  };
}

export type ReleaseModalModel = ReturnType<typeof useReleaseModal>;
