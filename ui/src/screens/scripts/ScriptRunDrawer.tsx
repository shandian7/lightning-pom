// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Descriptions, Drawer, Tag } from 'antd';
import { useEffect, useState } from 'react';
import { getScriptRun, isFailure, type CommandRun, type ScriptView } from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { IdentifierText } from '../../components/IdentifierText';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { useReadFailure } from '../../hooks/useReadFailure';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';

/** The drawer one script run opens; it owns the single-run read and its retry. */
export function ScriptRunDrawer(props: { script: ScriptView; runId: string; onClose: () => void }) {
  const [run, setRun] = useState<CommandRun | null>(null);
  const [readFailure, setReadFailure] = useReadFailure();
  const [attempt, setAttempt] = useState(0);
  const [loading, setLoading] = useState(true);
  const onFailure = useReport('script-run');

  useEffect(() => {
    let live = true;
    setLoading(true);
    void getScriptRun(props.script.id, props.runId).then((answer) => {
      if (!live) return;
      setLoading(false);
      if (isFailure(answer)) {
        setReadFailure(answer);
        // The run's drawer owns the refusal; only a shell decision still reaches the alert region.
        onFailure(escalatedFailure([answer]));
        return;
      }
      setReadFailure(null);
      onFailure(null);
      setRun(answer);
    });
    return () => {
      live = false;
    };
  }, [onFailure, props.script.id, props.runId, attempt, setReadFailure]);

  return (
    <Drawer
      title={t('scripts.history.title', { name: props.script.name })}
      open
      onClose={props.onClose}
    >
      <InlineFailures failures={[readFailure]} onRetry={() => setAttempt((value) => value + 1)} />
      {run === null ? (
        <Alert type="info" title={loading ? t('app.loadingScreen') : t('scripts.detail.unread')} />
      ) : (
        <Descriptions
          column={1}
          items={[
            { key: 'status', label: t('common.status'), children: <Tag>{run.status}</Tag> },
            { key: 'exit', label: t('result.exitCode'), children: run.exitCode ?? '—' },
            {
              key: 'command',
              label: t('common.commandId'),
              children: <IdentifierText id={run.commandId} copyable />,
            },
            {
              key: 'agent',
              label: t('pipelines.agent'),
              children: <IdentifierText id={run.agentId} copyable />,
            },
            { key: 'stdout', label: t('scripts.history.stdoutBytes'), children: run.stdoutBytes },
            { key: 'stderr', label: t('scripts.history.stderrBytes'), children: run.stderrBytes },
            {
              key: 'failure',
              label: t('scripts.history.failureReason'),
              children: run.failureReason ?? '—',
            },
            {
              key: 'started',
              label: t('scripts.history.startedAt'),
              children: run.startedAtEpochMillis == null ? '—' : when(run.startedAtEpochMillis),
            },
            {
              key: 'finished',
              label: t('scripts.history.finishedAt'),
              children: run.finishedAtEpochMillis == null ? '—' : when(run.finishedAtEpochMillis),
            },
          ]}
        />
      )}
    </Drawer>
  );
}
