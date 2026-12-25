// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useRef, useState } from 'react';
import {
  abortCommand,
  dispatchCommand,
  getCommandRun,
  isFailure,
  listRunningCommands,
  readFiledInstruction,
  type AbortAnswer,
  type Agent,
  type CommandRun,
  type Failure,
  type FiledInstruction,
  type RunningCommandsPage,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';
import { useRunPolling } from '../../hooks/useRunPolling';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';

export type DispatchValues = {
  argv: string;
  rootId?: string;
  relativePath?: string;
  timeoutMillis: number;
  environment?: string;
};

/**
 * The command tab's heartbeat mirror, dispatch form state and abort flow. The two busy flags stay
 * separate - a short dispatch answer must not put the abort button into a loading state for the whole run.
 */
export function useMachineCommands(agent: Agent) {
  const onReadFailure = useReport('machine');
  // Abort, dispatch and the run poll are operations: their refusals keep going to the shell.
  const onWriteFailure = useReport('machine-write');
  const [running, setRunning] = useState<RunningCommandsPage | null>(null);
  const [readFailures, setReadFailures] = useState<{
    running?: Failure;
    instruction?: Failure;
  }>({});
  const readFailuresRef = useRef<{ running?: Failure; instruction?: Failure }>({});
  const noteReadFailure = useCallback(
    (key: 'running' | 'instruction', failure: Failure | null) => {
      const next = { ...readFailuresRef.current };
      if (failure === null) {
        delete next[key];
      } else {
        next[key] = failure;
      }
      readFailuresRef.current = next;
      setReadFailures(next);
      onReadFailure(escalatedFailure(Object.values(next)));
    },
    [onReadFailure],
  );
  const [reason, setReason] = useState('');
  const [dispatching, setDispatching] = useState(false);
  // Which row's abort is in flight, so one abort does not put every row into a loading state.
  const [abortingId, setAbortingId] = useState<string | null>(null);
  const [outcome, setOutcome] = useState<AbortAnswer | null>(null);
  const [instruction, setInstruction] = useState<FiledInstruction | null>(null);
  const [result, setResult] = useState<CommandRun | null>(null);
  // The row whose filed stop the panel last asked about, so the inline retry re-asks that same row.
  const askedInstruction = useRef<string | null>(null);
  const liveAgent = useRef(agent.id);
  liveAgent.current = agent.id;
  const pollRun = useRunPolling<CommandRun>({
    load: (runId, after) => getCommandRun(agent.id, runId, after),
    onFailure: onWriteFailure,
    onResult: setResult,
    isLive: () => liveAgent.current === agent.id,
    resetKey: agent.id,
  });
  const reloadRunning = useCallback(async () => {
    const answer = await listRunningCommands(agent.id);
    if (isFailure(answer)) {
      noteReadFailure('running', answer);
      return false;
    }
    noteReadFailure('running', null);
    setRunning(answer);
    return true;
  }, [agent.id, noteReadFailure]);

  useEffect(() => {
    setResult(null);
    setOutcome(null);
    setInstruction(null);
    askedInstruction.current = null;
    readFailuresRef.current = {};
    setReadFailures({});
    onReadFailure(null);
  }, [agent.id, onReadFailure]);

  const {
    refresh: refreshRunning,
    lastReadAt,
    stale,
  } = useLiveRefresh(reloadRunning, {
    active: (running?.commands.length ?? 0) > 0,
    subject: agent.id,
  });

  const askInstruction = useCallback(
    async (commandId: string) => {
      askedInstruction.current = commandId;
      const answer = await readFiledInstruction(agent.id, commandId);
      if (isFailure(answer)) {
        noteReadFailure('instruction', answer);
        return;
      }
      noteReadFailure('instruction', null);
      setInstruction(answer);
    },
    [agent.id, noteReadFailure],
  );

  const onAbort = useCallback(
    async (commandId: string) => {
      setAbortingId(commandId);
      const answer = await abortCommand(agent.id, commandId, reason);
      if (isFailure(answer)) {
        onWriteFailure(answer);
      } else {
        onWriteFailure(null);
        setOutcome(answer);
        setInstruction(null);
        if (answer.outcome === 'recorded') {
          void askInstruction(commandId);
        }
      }
      setAbortingId(null);
    },
    [agent.id, askInstruction, onWriteFailure, reason],
  );

  const onDispatch = useCallback(
    async (values: DispatchValues) => {
      const argv = values.argv.split('\n').filter((line) => line.length > 0);
      if (argv.length === 0) {
        onWriteFailure({
          kind: 'unknown',
          code: null,
          message: { key: 'agents.dispatch.needFirstArg' },
          detail: { key: 'common.noRequestSent' },
        });
        return;
      }
      const environment: Record<string, string> = {};
      for (const line of (values.environment ?? '').split('\n').filter((l) => l.length > 0)) {
        const at = line.indexOf('=');
        if (at <= 0) {
          onWriteFailure({
            kind: 'unknown',
            code: null,
            message: { key: 'agents.dispatch.badEnvLine' },
            detail: { text: line },
          });
          return;
        }
        environment[line.slice(0, at)] = line.slice(at + 1);
      }
      setDispatching(true);
      const answer = await dispatchCommand(agent.id, {
        argv,
        rootId: values.rootId?.length ? values.rootId : undefined,
        relativePath: values.relativePath?.length ? values.relativePath : undefined,
        timeoutMillis: values.timeoutMillis,
        environment: Object.keys(environment).length > 0 ? environment : undefined,
      });
      setDispatching(false);
      if (isFailure(answer)) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      void pollRun(answer.runId);
      void refreshRunning();
    },
    [agent.id, onWriteFailure, pollRun, refreshRunning],
  );

  const retryReads = () => {
    void refreshRunning();
    const id = askedInstruction.current;
    if (id !== null && readFailures.instruction !== undefined) {
      void askInstruction(id);
    }
  };

  const dismissOutcome = () => {
    setOutcome(null);
    setInstruction(null);
  };

  return {
    running,
    readFailures,
    reason,
    setReason,
    dispatching,
    abortingId,
    outcome,
    dismissOutcome,
    instruction,
    askInstruction,
    result,
    lastReadAt,
    stale,
    refreshRunning,
    retryReads,
    onAbort,
    onDispatch,
  };
}

export type MachineCommandsModel = ReturnType<typeof useMachineCommands>;
