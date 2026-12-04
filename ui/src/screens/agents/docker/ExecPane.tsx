import { Button, Input, Space, Tag, Typography } from 'antd';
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
import type { Reporter } from '../../../components/FailureAlert';
import { t } from '../../../i18n/i18n';

/** The poll cadence is an operator's typing latency, not a heartbeat; the backend answers incrementally. */
const POLL_MILLIS = 800;

/** The transcript stops growing long before the DOM complains, for the same reason the log pane caps itself. */
const DISPLAY_LIMIT = 512 * 1024;

/**
 * Where an open session survives the pane unmounting, keyed per agent: switching machines, or closing the
 * console, is not an operator's verdict on the session, but the pane is gone either way - without this the
 * agent's one exec slot would stay taken by a session nobody could name, let alone cancel. The pane writes
 * the id the moment it opens and reads it back on the next mount, so a return re-attaches instead of
 * opening a second session onto a slot that is already busy.
 */
function storageKey(agentId: string): string {
  return `lightningpom.exec.${agentId}`;
}

/**
 * One interactive exec session, REST-polled. The shape is the backend's own: open answers 202 with an id,
 * every poll carries the last `seq` so a repeat asks only for what is new, stdin is an explicit write, and
 * the exit code or the failure reason is shown the moment the view says the process is no longer running.
 * The transcript keeps stdout and stderr apart by color, not by reordering - a terminal that interleaves the
 * two streams is what the process actually printed.
 *
 * <p>The poll is self-scheduling rather than an interval: the next ask is written only after the previous
 * answer has been fully handled. An interval fires on the clock, so one slow answer - a big transcript, a
 * bad link - would overlap its successor, both reads would carry the same `lastSeq`, and the same chunks
 * would land in the transcript twice. The last sequence lives in a ref for the same reason: a state or
 * closure variable would fork one copy per poll instead of one for the session. Leaving the pane stops the
 * timer and cancels the session the way the log pane aborts its stream - an open process the console
 * abandoned is the slot the next exec finds busy.
 */
export function ExecPane(props: { agent: Agent; report: Reporter }) {
  const { agent } = props;
  const onFailure = props.report('docker.exec');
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
  const preRef = useRef<HTMLPreElement>(null);

  const clearPoll = useCallback(() => {
    if (pollRef.current !== null) {
      window.clearTimeout(pollRef.current);
      pollRef.current = null;
    }
    pendingPoll.current = null;
  }, []);

  const forgetSession = useCallback(() => {
    window.sessionStorage.removeItem(storageKey(agent.id));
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
            setChunks((current) => {
              // A running sum instead of a per-drop re-total: a transcript thousands of small chunks long
              // paid a full pass over the array for every chunk the display limit removed.
              let next = [...current, ...answer.chunks];
              for (const chunk of answer.chunks) {
                transcriptBytes.current += chunk.text.length;
              }
              while (transcriptBytes.current > DISPLAY_LIMIT && next.length > 1) {
                const first = next[0];
                if (first === undefined) {
                  break;
                }
                transcriptBytes.current -= first.text.length;
                next = next.slice(1);
              }
              return next;
            });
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
    const read = (): { execId: string; containerId: string; lastSeq: number } | null => {
      try {
        const raw = window.sessionStorage.getItem(storageKey(agent.id));
        return raw === null
          ? null
          : (JSON.parse(raw) as { execId: string; containerId: string; lastSeq: number });
      } catch {
        return null;
      }
    };
    const stored = read();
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
      const raw = window.sessionStorage.getItem(storageKey(agent.id));
      if (raw !== null) {
        try {
          const stored = JSON.parse(raw) as { execId: string; containerId: string };
          if (stored.execId.length > 0 && stored.containerId.length > 0) {
            void cancelExec(agent.id, stored.containerId, stored.execId);
          }
        } catch {
          // A half-written entry cancels nothing; there is nothing left to name.
        }
      }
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
    window.sessionStorage.setItem(
      storageKey(agent.id),
      JSON.stringify({ execId: answer.execId, containerId: id, lastSeq: 0 }),
    );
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

  return (
    <Space orientation="vertical" size={12} style={{ width: '100%' }}>
      <Space size={8} wrap>
        <Typography.Text>{t('docker.logs.container')}</Typography.Text>
        <Input
          placeholder={t('docker.logs.containerPlaceholder')}
          value={containerId}
          onChange={(event) => setContainerId(event.target.value)}
          style={{ width: 280 }}
          disabled={running}
        />
        <Input
          placeholder={t('docker.exec.user')}
          value={user}
          onChange={(event) => setUser(event.target.value)}
          style={{ width: 140 }}
          disabled={running}
        />
        {execId !== null ? (
          <Typography.Text code style={{ fontSize: 'var(--lp-font-xs)' }}>
            {t('docker.exec.session')} {execId.slice(0, 8)}
          </Typography.Text>
        ) : null}
      </Space>
      <Input.TextArea
        rows={3}
        value={argv}
        onChange={(event) => setArgv(event.target.value)}
        disabled={running}
        placeholder={t('docker.exec.argv')}
      />
      <Space size={8}>
        {running ? (
          <>
            <Tag color="processing">{t('docker.exec.running')}</Tag>
            <Button danger onClick={() => void onCancel()}>
              {t('docker.exec.cancel')}
            </Button>
          </>
        ) : (
          <Button
            type="primary"
            disabled={containerId.trim().length === 0 || argv.trim().length === 0}
            onClick={() => void onOpen()}
          >
            {t('docker.exec.open')}
          </Button>
        )}
        {exit !== null ? (
          exit.failed !== null ? (
            <Tag color="error">{t('docker.exec.failed', { reason: exit.failed })}</Tag>
          ) : (
            <Tag color={exit.exitCode === 0 ? 'success' : 'warning'}>
              {t('docker.exec.exited', { code: exit.exitCode ?? -1 })}
            </Tag>
          )
        ) : null}
      </Space>
      <pre
        ref={preRef}
        style={{
          margin: 'var(--lp-space-0)',
          padding: 'var(--lp-space-2)',
          maxHeight: 320,
          overflow: 'auto',
          background: 'rgba(0,0,0,0.85)',
          color: '#d4d4d4',
          fontSize: 'var(--lp-font-xs)',
          minHeight: 120,
          whiteSpace: 'pre-wrap',
          wordBreak: 'break-all',
        }}
      >
        {chunks.length === 0
          ? t('docker.exec.empty')
          : chunks.map((chunk) => (
              <span
                key={chunk.seq}
                style={chunk.stream === 'STDERR' ? { color: '#f87171' } : undefined}
              >
                {chunk.text}
              </span>
            ))}
      </pre>
      <Space.Compact style={{ width: '100%' }}>
        <Input
          placeholder={t('docker.exec.stdin')}
          value={stdin}
          onChange={(event) => setStdin(event.target.value)}
          onPressEnter={() => void onSend()}
          disabled={execId === null}
        />
        <Button onClick={() => void onSend()} disabled={execId === null || stdin.length === 0}>
          {t('docker.exec.send')}
        </Button>
        <Button onClick={() => void onEof()} disabled={execId === null}>
          {t('docker.exec.eof')}
        </Button>
      </Space.Compact>
    </Space>
  );
}
