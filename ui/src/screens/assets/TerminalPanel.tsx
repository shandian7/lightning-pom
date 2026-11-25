import '@xterm/xterm/css/xterm.css';
import { FitAddon } from '@xterm/addon-fit';
import { DisconnectOutlined } from '@ant-design/icons';
import { Terminal as XTerm } from '@xterm/xterm';
import { Button, Card, Spin, Tag, Typography } from 'antd';
import { useEffect, useRef, useState } from 'react';
import { isFailure, terminalTicket, type AssetView, type Failure } from '../../api/api';
import { resolve, t, type MessageKey } from '../../i18n/i18n';
import { terminalExitKey } from './terminalExit';

/**
 * One asset's interactive shell, as the asset page's 终端 tab. It fetches its own one-time ticket on mount
 * and then drives one WebSocket; the ticket is fetched here rather than by the caller so a remount (for
 * example under React's development double effect) mints a fresh one instead of presenting a consumed
 * token.
 *
 * <p>The dark viewport is the terminal's stage, and it is never a dead black rectangle: while connecting it
 * carries a spinner, and when the connection fails it carries the operator's own sentence (the code-resolved
 * one, not the backend's English prose) with the fix for that particular failure as a button - probe an
 * unpinned host key, jump to the connection settings for a changed key or refused credentials, reconnect for
 * a transient fault. The backend prose and the machine code fold away under "technical detail" rather than
 * leading. Only a live session shows the audit hint; a closed one keeps its last output and offers reconnect.
 */
export function TerminalPanel(props: {
  asset: AssetView;
  /** Whether this operator may probe; an unpinned key with no probe grant falls back to the settings tab. */
  canProbe: boolean;
  onProbe: () => Promise<void>;
  onOpenConnection: () => void;
}) {
  const { asset } = props;
  const container = useRef<HTMLDivElement>(null);
  const [failure, setFailure] = useState<Failure | null>(null);
  const [status, setStatus] = useState<'connecting' | 'open' | 'closed' | 'failed'>('connecting');
  const [exitNote, setExitNote] = useState<string | null>(null);
  const [attempt, setAttempt] = useState(0);
  const [probing, setProbing] = useState(false);

  // The attempt counter is the reconnect trigger; the body deliberately reads only the asset and the container.
  useEffect(() => {
    setFailure(null);
    setStatus('connecting');
    setExitNote(null);

    let cancelled = false;
    let socket: WebSocket | null = null;
    let terminal: XTerm | null = null;
    let fit: FitAddon | null = null;
    let onWindowResize: (() => void) | null = null;

    const connect = async () => {
      const answer = await terminalTicket(asset.id);
      if (cancelled) {
        return;
      }
      if (isFailure(answer)) {
        setFailure(answer);
        setStatus('failed');
        return;
      }
      if (container.current === null) {
        return;
      }
      terminal = new XTerm({
        fontSize: 14,
        cursorBlink: true,
        theme: { background: '#1e1e1e', foreground: '#d4d4d4' },
      });
      fit = new FitAddon();
      terminal.loadAddon(fit);
      terminal.open(container.current);
      fit.fit();

      const scheme = window.location.protocol === 'https:' ? 'wss' : 'ws';
      socket = new WebSocket(
        `${scheme}://${window.location.host}${answer.wsPath}?ticket=${encodeURIComponent(answer.ticket)}`,
      );
      const send = (payload: object) => {
        if (socket !== null && socket.readyState === WebSocket.OPEN) {
          socket.send(JSON.stringify(payload));
        }
      };
      terminal.onData((data) => send({ type: 'input', data }));
      terminal.onResize(({ cols, rows }) => send({ type: 'resize', cols, rows }));
      socket.onmessage = (event) => {
        let frame: TerminalFrame;
        try {
          frame = JSON.parse(event.data as string) as TerminalFrame;
        } catch {
          return;
        }
        if (frame.type === 'ready') {
          setStatus('open');
          fit?.fit();
          terminal?.focus();
        } else if (frame.type === 'output') {
          terminal?.write(frame.data ?? '');
        } else if (frame.type === 'exit') {
          setStatus('closed');
          const key = terminalExitKey(frame.reason);
          setExitNote(
            key === 'terminal.exit' ? t(key, { code: String(frame.code ?? '-') }) : t(key),
          );
        } else if (frame.type === 'error') {
          setFailure(
            frameFailure(typeof frame.code === 'string' ? frame.code : undefined, frame.error),
          );
          setStatus('failed');
        }
      };
      socket.onclose = () => {
        // A handshake that never became ready is a failure, not a spinner that never ends.
        setStatus((current) =>
          current === 'connecting' ? 'failed' : current === 'open' ? 'closed' : current,
        );
      };
      onWindowResize = () => fit?.fit();
      window.addEventListener('resize', onWindowResize);
    };
    void connect();

    return () => {
      cancelled = true;
      if (onWindowResize !== null) {
        window.removeEventListener('resize', onWindowResize);
      }
      socket?.close();
      terminal?.dispose();
    };
  }, [asset, attempt]);

  const retry = () => setAttempt((current) => current + 1);
  const probe = async () => {
    setProbing(true);
    await props.onProbe();
    setProbing(false);
  };

  const statusText =
    status === 'connecting'
      ? t('terminal.connecting')
      : status === 'open'
        ? t('terminal.open')
        : status === 'failed'
          ? t('terminal.failed')
          : t('terminal.closed');
  const statusColor =
    status === 'open'
      ? 'success'
      : status === 'connecting'
        ? 'processing'
        : status === 'failed'
          ? 'error'
          : 'default';

  // The fix follows the failure: an unpinned key is one probe away, a changed key or refused credentials is
  // a settings-tab trip, and anything transient is a reconnect. Reconnecting an unpinned key would only fail
  // again, so it is deliberately not the offered action.
  const code = failure?.code ?? null;
  const action =
    code === 'HOST_KEY_UNPINNED' && props.canProbe
      ? { label: t('terminal.probeAction'), onClick: () => void probe() }
      : code === 'HOST_KEY_UNPINNED' || code === 'HOST_KEY_CHANGED' || code === 'SSH_AUTH_FAILED'
        ? { label: t('terminal.openConnection'), onClick: props.onOpenConnection }
        : { label: t('terminal.reconnect'), onClick: retry };

  return (
    <Card title={t('terminal.title', { name: asset.name })}>
      <div className="lp-terminal-bar">
        <Tag color={statusColor}>{statusText}</Tag>
        {status === 'open' ? (
          <Typography.Text type="secondary">{t('terminal.hint')}</Typography.Text>
        ) : null}
        {status === 'closed' ? (
          <>
            {exitNote !== null ? (
              <Typography.Text type="secondary">{exitNote}</Typography.Text>
            ) : null}
            <Button size="small" onClick={retry}>
              {t('terminal.reconnect')}
            </Button>
          </>
        ) : null}
      </div>
      {/* The stage is dark regardless of theme, matching the xterm palette it hosts; the state overlays are
          painted in that same fixed palette (see styles.css), not the console's light/dark tokens. */}
      <div className="lp-terminal-stage">
        <div ref={container} className="lp-terminal-xterm" />
        {status === 'connecting' ? (
          <div className="lp-terminal-state">
            <Spin />
            <div className="lp-terminal-state-title">
              {t('terminal.connectingName', { name: asset.name })}
            </div>
          </div>
        ) : null}
        {status === 'failed' ? (
          <div className="lp-terminal-state">
            <DisconnectOutlined className="lp-terminal-state-icon" />
            <div className="lp-terminal-state-title">
              {failure !== null
                ? resolve(failure.detail ?? failure.message)
                : t('failure.terminalFailed')}
            </div>
            <div className="lp-terminal-state-actions">
              <Button type="primary" loading={probing} onClick={action.onClick}>
                {action.label}
              </Button>
            </div>
            {failure !== null ? (
              <details className="lp-terminal-tech">
                <summary>{t('terminal.techDetail')}</summary>
                {failure.detail ? (
                  <div className="lp-terminal-tech-prose">{resolve(failure.message)}</div>
                ) : null}
                {failure.code !== null ? <code>{failure.code}</code> : null}
              </details>
            ) : null}
          </div>
        ) : null}
      </div>
    </Card>
  );
}

interface TerminalFrame {
  type?: string;
  data?: string;
  code?: string | number;
  error?: string;
  reason?: string;
}

const FRAME_MESSAGES: Record<string, MessageKey> = {
  ASSET_UNREACHABLE: 'failure.code.assetUnreachable',
  SSH_AUTH_FAILED: 'failure.code.sshAuthFailed',
  HOST_KEY_CHANGED: 'failure.code.hostKeyChanged',
  HOST_KEY_UNPINNED: 'failure.code.hostKeyUnpinned',
  TERMINAL_LIMIT: 'failure.code.terminalLimit',
  TERMINAL_TICKET_EXPIRED: 'failure.code.terminalTicketExpired',
  NOT_FOUND: 'failure.code.notFound',
  INVALID_REQUEST: 'failure.code.invalidRequest',
};

function frameFailure(code: string | undefined, message: string | undefined): Failure {
  const known = code === undefined ? undefined : FRAME_MESSAGES[code];
  return {
    kind: 'unknown',
    code: code ?? null,
    message:
      message !== undefined && message.length > 0
        ? { text: message }
        : known !== undefined
          ? { key: known }
          : code !== undefined
            ? { text: code }
            : { key: 'failure.terminalFailed' },
    detail:
      known !== undefined && message !== undefined && message.length > 0
        ? { key: known }
        : undefined,
  };
}
