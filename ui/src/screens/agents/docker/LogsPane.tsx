import { Alert, Button, InputNumber, Space, Switch, Typography } from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import { openLogStream, type Agent, type LogStreamEvent } from '../../../api/api';
import type { Reporter } from '../../../components/FailureAlert';
import { ContainerSelect } from '../../../components/selectors/domainSelectors';
import { t } from '../../../i18n/i18n';

/** The pane stops appending long before the DOM does: half a megabyte of log is more than a screen holds usefully. */
const DISPLAY_LIMIT = 512 * 1024;

/**
 * One container's log. The snapshot (`follow` off) is the common case and ends by itself; `follow` keeps the
 * body open after the snapshot, which is why the stop button owns an `AbortController` - aborting is what
 * sends the machine the cancel frame, per the route's contract. A failure that arrives after the headers
 * have gone out is an event in the stream, and it is shown as the sentence the backend sent.
 */
export function LogsPane(props: { agent: Agent; report: Reporter }) {
  const { agent } = props;
  const onFailure = props.report('docker.logs');
  const [containerId, setContainerId] = useState('');
  const [tail, setTail] = useState(200);
  const [follow, setFollow] = useState(false);
  const [text, setText] = useState('');
  const [terminal, setTerminal] = useState<{ kind: 'closed' | 'failed'; reason: string } | null>(
    null,
  );
  const [running, setRunning] = useState(false);
  const abortRef = useRef<AbortController | null>(null);
  const preRef = useRef<HTMLPreElement>(null);

  useEffect(() => {
    // Leaving the pane (or the machine) stops the stream: a body held open after the operator moved on is
    // exactly the slow consumer the backend ends with a sentence, so the console closes it first.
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
    const id = containerId.trim();
    if (id.length === 0) {
      return;
    }
    abortRef.current?.abort();
    const controller = new AbortController();
    abortRef.current = controller;
    setText('');
    setTerminal(null);
    setRunning(true);
    const failure = await openLogStream(agent.id, id, tail, follow, controller.signal, onEvent);
    if (controller.signal.aborted) {
      return;
    }
    abortRef.current = null;
    setRunning(false);
    if (failure !== null) {
      // A refusal before the stream started: the same four-state the other Docker reads use.
      onFailure(failure);
    }
  }, [agent.id, containerId, follow, onFailure, onEvent, tail]);

  return (
    <Space orientation="vertical" size={12} style={{ width: '100%' }}>
      <Space size={8} wrap>
        <Typography.Text>{t('docker.logs.container')}</Typography.Text>
        <ContainerSelect
          agentId={agent.id}
          ariaLabel={t('docker.logs.container')}
          placeholder={t('docker.logs.containerPlaceholder')}
          value={containerId === '' ? undefined : containerId}
          onChange={(next) => setContainerId(String(next ?? ''))}
          allowClear
          style={{ width: 280 }}
          disabled={running}
        />
        <Typography.Text>{t('docker.logs.tail')}</Typography.Text>
        <InputNumber
          min={1}
          max={1000}
          value={tail}
          onChange={(value) => setTail(value ?? 200)}
          disabled={running}
        />
        <Typography.Text>{t('docker.logs.follow')}</Typography.Text>
        <Switch checked={follow} onChange={setFollow} disabled={running} />
        {running ? (
          <Button danger onClick={stop}>
            {t('docker.logs.stop')}
          </Button>
        ) : (
          <Button
            type="primary"
            disabled={containerId.trim().length === 0}
            onClick={() => void start()}
          >
            {t('docker.logs.start')}
          </Button>
        )}
      </Space>
      {terminal !== null ? (
        <Alert
          type={terminal.kind === 'failed' ? 'error' : 'success'}
          showIcon
          title={t(
            terminal.kind === 'failed' ? 'docker.logs.endedFailed' : 'docker.logs.endedClosed',
            {
              reason: terminal.reason,
            },
          )}
        />
      ) : null}
      <pre
        ref={preRef}
        style={{
          margin: 'var(--lp-space-0)',
          padding: 'var(--lp-space-2)',
          maxHeight: 360,
          overflow: 'auto',
          background: 'var(--lp-panel-2)',
          fontSize: 'var(--lp-font-xs)',
          whiteSpace: 'pre-wrap',
          wordBreak: 'break-all',
        }}
      >
        {text || t('docker.logs.empty')}
      </pre>
    </Space>
  );
}
