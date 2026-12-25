// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Button, Drawer, InputNumber, Space, Switch, Typography } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import type { Agent } from '../../../api/api';
import { openSwarmLogStream } from '../../../api/api';
import { useReport } from '../../../components/FailureReporter';
import { t } from '../../../i18n/i18n';
import { useLogStream } from './useLogStream';

export function SwarmLogsDrawer(props: {
  agent: Agent;
  target: { kind: 'service' | 'task'; id: string; label: string } | null;
  onClose: () => void;
}) {
  const onFailure = useReport('docker.swarm.logs');
  const [follow, setFollow] = useState(false);
  const [tail, setTail] = useState(200);
  const { text, terminal, running, start: startStream, stop } = useLogStream(onFailure);
  const target = props.target;
  const agentId = props.agent.id;

  const start = useCallback(async () => {
    if (target === null) {
      return;
    }
    await startStream((signal, onEvent) =>
      openSwarmLogStream(agentId, target.kind, target.id, tail, follow, signal, onEvent),
    );
  }, [agentId, follow, startStream, tail, target]);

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
          background: 'var(--lp-panel-2)',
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
