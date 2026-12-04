import { Alert, Button, Drawer, InputNumber, Space, Switch, Typography } from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import type { Agent } from '../../../api/api';
import { openSwarmLogStream, type LogStreamEvent } from '../../../api/api';
import type { Reporter } from '../../../components/FailureAlert';
import { t } from '../../../i18n/i18n';

/** The pane stops appending long before the DOM does: half a megabyte is more than a screen holds usefully. */
export const DISPLAY_LIMIT = 512 * 1024;

export function SwarmLogsDrawer(props: {
  agent: Agent;
  target: { kind: 'service' | 'task'; id: string; label: string } | null;
  report: Reporter;
  onClose: () => void;
}) {
  const onFailure = props.report('docker.swarm.logs');
  const [text, setText] = useState('');
  const [terminal, setTerminal] = useState<{ kind: 'closed' | 'failed'; reason: string } | null>(
    null,
  );
  const [running, setRunning] = useState(false);
  const [follow, setFollow] = useState(false);
  const [tail, setTail] = useState(200);
  const abortRef = useRef<AbortController | null>(null);

  useEffect(() => {
    return () => abortRef.current?.abort();
  }, []);

  const onEvent = useCallback((event: LogStreamEvent) => {
    if (event.kind === 'text') {
      setText((current) => {
        const next = current + event.text;
        return next.length > DISPLAY_LIMIT ? next.slice(next.length - DISPLAY_LIMIT) : next;
      });
      return;
    }
    setTerminal({ kind: event.kind, reason: event.reason });
  }, []);

  const stop = useCallback(() => {
    abortRef.current?.abort();
    abortRef.current = null;
    setRunning(false);
  }, []);

  const start = useCallback(async () => {
    if (props.target === null) {
      return;
    }
    abortRef.current?.abort();
    const controller = new AbortController();
    abortRef.current = controller;
    setText('');
    setTerminal(null);
    setRunning(true);
    const failure = await openSwarmLogStream(
      props.agent.id,
      props.target.kind,
      props.target.id,
      tail,
      follow,
      controller.signal,
      onEvent,
    );
    if (controller.signal.aborted) {
      return;
    }
    abortRef.current = null;
    setRunning(false);
    if (failure !== null) {
      onFailure(failure);
    }
  }, [follow, onEvent, onFailure, props.agent.id, props.target, tail]);

  // The stream starts when the drawer opens or the target changes; follow/tail apply on the next open,
  // which is what the controls' disabled-while-running state says.
  // biome-ignore lint/correctness/useExhaustiveDependencies: start is intentionally not a dependency
  useEffect(() => {
    if (props.target !== null) {
      void start();
    } else {
      // Closing the drawer (target becomes null) ends the stream immediately rather than at unmount.
      stop();
    }
  }, [props.target]);

  return (
    <Drawer
      title={t('docker.swarm.logsFor', { name: props.target?.label ?? '' })}
      size={720}
      open={props.target !== null}
      onClose={() => {
        stop();
        props.onClose();
      }}
      extra={
        <Space>
          <Typography.Text>{t('docker.logs.tail')}</Typography.Text>
          <InputNumber
            min={1}
            max={1000}
            value={tail}
            disabled={running}
            onChange={(value) => setTail(value ?? 200)}
          />
          <Typography.Text>{t('docker.logs.follow')}</Typography.Text>
          <Switch checked={follow} disabled={running} onChange={setFollow} />
          {running ? (
            <Button danger onClick={stop}>
              {t('docker.logs.stop')}
            </Button>
          ) : (
            <Button type="primary" onClick={() => void start()}>
              {t('docker.logs.start')}
            </Button>
          )}
        </Space>
      }
    >
      {terminal !== null ? (
        <Alert
          type={terminal.kind === 'failed' ? 'error' : 'success'}
          showIcon
          title={t(
            terminal.kind === 'failed' ? 'docker.logs.endedFailed' : 'docker.logs.endedClosed',
            { reason: terminal.reason },
          )}
          style={{ marginBottom: 'var(--lp-space-2)' }}
        />
      ) : null}
      <pre
        style={{
          margin: 'var(--lp-space-0)',
          padding: 'var(--lp-space-2)',
          maxHeight: 'calc(100vh - 220px)',
          overflow: 'auto',
          background: 'rgba(128,128,128,0.08)',
          fontSize: 'var(--lp-font-xs)',
          whiteSpace: 'pre-wrap',
          wordBreak: 'break-all',
        }}
      >
        {text || t('docker.logs.empty')}
      </pre>
    </Drawer>
  );
}
