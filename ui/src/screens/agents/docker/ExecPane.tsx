// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Input, Space, Tag, Typography } from 'antd';
import { useRef } from 'react';
import type { Agent } from '../../../api/api';
import { t } from '../../../i18n/i18n';
import { ContainerPicker } from './ContainerPicker';
import { useExecSession } from './useExecSession';

/**
 * One interactive exec session, REST-polled. The shape is the backend's own: open answers 202 with an id,
 * every poll carries the last `seq` so a repeat asks only for what is new, stdin is an explicit write, and
 * the exit code or the failure reason is shown the moment the view says the process is no longer running.
 * The transcript keeps stdout and stderr apart by color, not by reordering - a terminal that interleaves the
 * two streams is what the process actually printed.
 */
export function ExecPane(props: { agent: Agent }) {
  const { agent } = props;
  const preRef = useRef<HTMLPreElement>(null);
  const {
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
  } = useExecSession(agent);

  return (
    <Space orientation="vertical" size={12} style={{ width: '100%' }}>
      <Space size={8} wrap>
        <ContainerPicker
          agentId={agent.id}
          value={containerId}
          onChange={setContainerId}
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
      <pre ref={preRef} className="lp-code-view" style={{ maxHeight: 320, minHeight: 120 }}>
        {chunks.length === 0
          ? t('docker.exec.empty')
          : chunks.map((chunk) => (
              <span
                key={chunk.seq}
                className={chunk.stream === 'STDERR' ? 'lp-code-stderr' : undefined}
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
