// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Button, InputNumber, Space, Switch, Typography } from 'antd';
import { useCallback, useRef, useState } from 'react';
import { openLogStream, type Agent } from '../../../api/api';
import { useReport } from '../../../components/FailureReporter';
import { t } from '../../../i18n/i18n';
import { ContainerPicker } from './ContainerPicker';
import { useLogStream } from './useLogStream';

/**
 * One container's log. The snapshot (`follow` off) is the common case and ends by itself; `follow` keeps the
 * body open after the snapshot, which is why the stop button owns an `AbortController` - aborting is what
 * sends the machine the cancel frame, per the route's contract. A failure that arrives after the headers
 * have gone out is an event in the stream, and it is shown as the sentence the backend sent.
 */
export function LogsPane(props: { agent: Agent }) {
  const { agent } = props;
  const onFailure = useReport('docker.logs');
  const [containerId, setContainerId] = useState('');
  const [tail, setTail] = useState(200);
  const [follow, setFollow] = useState(false);
  const preRef = useRef<HTMLPreElement>(null);
  const { text, terminal, running, start: startStream, stop } = useLogStream(onFailure);

  const start = useCallback(async () => {
    const id = containerId.trim();
    if (id.length === 0) {
      return;
    }
    await startStream((signal, onEvent) =>
      openLogStream(agent.id, id, tail, follow, signal, onEvent),
    );
  }, [agent.id, containerId, follow, startStream, tail]);

  return (
    <Space orientation="vertical" size={12} style={{ width: '100%' }}>
      <Space size={8} wrap>
        <ContainerPicker
          agentId={agent.id}
          value={containerId}
          onChange={setContainerId}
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
