// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useRef, useState } from 'react';
import {
  cancelExec,
  closeExecInput,
  inputExec,
  isFailure,
  openExec,
  viewExec,
  type Agent,
  type ExecChunk,
} from '../../../api/api';
import { useReport } from '../../../components/FailureReporter';
import {
  cancelStoredSession,
  forgetExecSession,
  readStoredSession,
  storeExecSession,
} from './execSessionStorage';
import { appendChunks } from './execTranscript';

/** The poll cadence is an operator's typing latency, not a heartbeat; the backend answers incrementally. */
const POLL_MILLIS = 800;

/**
 * State, poll scheduling and write actions of one interactive exec session. An open session survives the
 * pane unmounting (see `execSessionStorage`): switching machines, or closing the console, is not an
 * operator's verdict on the session, but without the stored id the agent's one exec slot stays taken by
 * a session nobody could name, let alone cancel.
 */
export function useExecSession(agent: Agent) {
  const onFailure = useReport('docker.exec');
  const [containerId, setContainerId] = useState('');
  const [argv, setArgv] = useState('/bin/sh\n-c\necho hello from docker exec');
  const [user, setUser] = useState('');
  const [execId, setExecId] = useState<string | null>(null);
  const [running, setRunning] = useState(false);
  const [chunks, setChunks] = useState<ExecChunk[]>([]);
  const [exit, setExit] = useState<{ exitCode: number | null; failed: string | null } | null>(null);
  const [stdin, setStdin] = useState('');
  const pollRef = useRef<number | null>(null);
  const pendingPoll = useRef<{ id: string; container: string; delay: number } | null>(null);
  const lastSeqRef = useRef(0);
  const transcriptBytes = useRef(0);

  const clearPoll = useCallback(() => {
    if (pollRef.current !== null) {
      window.clearTimeout(pollRef.current);
      pollRef.current = null;
    }
    pendingPoll.current = null;
  }, []);

  const forgetSession = useCallback(() => {
    forgetExecSession(agent.id);
  }, [agent.id]);

  /** One answer fully handled; the next ask only exists once this has run. */
  const schedule = useCallback(
    (id: string, container: string, delay: number) => {
      clearPoll();
      pendingPoll.current = { id, container, delay };
      if (document.visibilityState !== 'visible') {
        return;
      }
      pollRef.current = window.setTimeout(() => {
        pollRef.current = null;
        pendingPoll.current = null;
        void (async () => {
          let answer: Awaited<ReturnType<typeof viewExec>>;
          try {
            answer = await viewExec(agent.id, container, id, lastSeqRef.current);
          } catch {
            // A network-level refusal (the request never got an answer at all): the poll stops, the
            // stored id stays, and the next mount's re-attach is the retry - the same bet the cleanup's
            // best-effort cancel makes.
            clearPoll();
            setRunning(false);
            return;
          }
          if (isFailure(answer)) {
            clearPoll();
            forgetSession();
            setRunning(false);
            onFailure(answer);
            return;
          }
          onFailure(null);
          const newest = answer.chunks[answer.chunks.length - 1];
          if (newest !== undefined) {
            lastSeqRef.current = newest.seq;
            setChunks((current) => appendChunks(current, answer.chunks, transcriptBytes));
          }
          if (!answer.running) {
            clearPoll();
            forgetSession();
            setRunning(false);
            setExit({ exitCode: answer.exitCode, failed: answer.failed });
            return;
          }
          schedule(id, container, POLL_MILLIS);
        })();
      }, delay);
    },
    [agent.id, clearPoll, forgetSession, onFailure],
  );

  useEffect(() => {
    const onVisibility = () => {
      if (
        document.visibilityState === 'visible' &&
        pendingPoll.current !== null &&
        pollRef.current === null
      ) {
        const pending = pendingPoll.current;
        schedule(pending.id, pending.container, pending.delay);
      }
    };
    document.addEventListener('visibilitychange', onVisibility);
    return () => document.removeEventListener('visibilitychange', onVisibility);
  }, [schedule]);

  useEffect(() => {
    // A session this pane opened on an earlier mount: re-attach instead of leaving it unnamed. The view
    // answers with the chunks after the stored sequence, so a fresh poll lands exactly where leaving did.
    const stored = readStoredSession(agent.id);
    if (stored === null || stored.execId.length === 0 || stored.containerId.length === 0) {
      return () => undefined;
    }
    lastSeqRef.current = stored.lastSeq;
    transcriptBytes.current = 0;
    setContainerId(stored.containerId);
    setExecId(stored.execId);
    setRunning(true);
    schedule(stored.execId, stored.containerId, 0);
    return () => undefined;
  }, [agent.id, schedule]);

  useEffect(() => {
    // Leaving the pane (or the machine) stops the poll and releases the session: the agent runs one exec
    // at a time, and an abandoned interactive shell holds that slot until it exits on its own - which it
    // may never do. The cancel is idempotent once the session ended, so a race with a natural exit is
    // safe; StrictMode's practice unmount in development may cancel a freshly re-attached session, which
    // is a development-only cost and the reason the cancel is best-effort rather than awaited. The
    // stored id deliberately survives this cleanup: a cancel whose request did not land is exactly the
    // case the next mount's re-attach exists for, and a session that did end answers the view with its
    // end, which clears the entry then.
    return () => {
      clearPoll();
      cancelStoredSession(agent.id);
    };
  }, [agent.id, clearPoll]);

  const onOpen = useCallback(async () => {
    const id = containerId.trim();
    const command = argv.split('\n').filter((line) => line.length > 0);
    if (id.length === 0 || command.length === 0) {
      return;
    }
    const answer = await openExec(
      agent.id,
      id,
      command,
      user.trim().length > 0 ? user.trim() : undefined,
    );
    if (isFailure(answer)) {
      onFailure(answer);
      return;
    }
    onFailure(null);
    lastSeqRef.current = 0;
    transcriptBytes.current = 0;
    setChunks([]);
    setExit(null);
    setExecId(answer.execId);
    setRunning(true);
    storeExecSession(agent.id, { execId: answer.execId, containerId: id, lastSeq: 0 });
    schedule(answer.execId, id, POLL_MILLIS);
  }, [agent.id, argv, containerId, onFailure, schedule, user]);

  const onCancel = useCallback(async () => {
    if (execId === null) {
      return;
    }
    clearPoll();
    const answer = await cancelExec(agent.id, containerId.trim(), execId);
    if (answer !== true) {
      onFailure(answer);
      return;
    }
    onFailure(null);
    forgetSession();
    setRunning(false);
    setExit({ exitCode: null, failed: 'CANCELLED' });
  }, [agent.id, clearPoll, containerId, execId, forgetSession, onFailure]);

  const onSend = useCallback(async () => {
    if (execId === null || stdin.length === 0) {
      return;
    }
    const answer = await inputExec(agent.id, containerId.trim(), execId, stdin);
    if (answer !== true) {
      onFailure(answer);
      return;
    }
    onFailure(null);
    setStdin('');
  }, [agent.id, containerId, execId, onFailure, stdin]);

  const onEof = useCallback(async () => {
    if (execId === null) {
      return;
    }
    const answer = await closeExecInput(agent.id, containerId.trim(), execId);
    if (answer !== true) {
      onFailure(answer);
      return;
    }
    onFailure(null);
  }, [agent.id, containerId, execId, onFailure]);

  return {
    containerId,
    setContainerId,
    argv,
    setArgv,
    user,
    setUser,
    execId,
    running,
    chunks,
    exit,
    stdin,
    setStdin,
    onOpen,
    onCancel,
    onSend,
    onEof,
  };
}
