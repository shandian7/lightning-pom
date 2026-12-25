// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ReloadOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Flex, Space, Tag, Typography } from 'antd';
import type { Agent } from '../../api/api';
import { ReadableTable } from '../../components/ReadableTable';
import { InlineFailures } from '../../components/InlineFailures';
import { ReadStamp } from '../../hooks/useLiveRefresh';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';
import { instructionStateKey, runningEmptyKey } from './runKeys';
import { runningCommandColumns } from './machineCommandColumns';
import { MachineDispatchForm } from './MachineDispatchForm';
import { useMachineCommands } from './useMachineCommands';

/**
 * The command tab: the heartbeat mirror and the synchronous dispatch form. The two busy flags stay
 * separate - a short dispatch answer must not put the abort button into a loading state for the whole run.
 */
export function MachineCommands(props: { agent: Agent }) {
  const { agent } = props;
  const commands = useMachineCommands(agent);
  const {
    running,
    readFailures,
    reason,
    abortingId,
    outcome,
    instruction,
    dispatching,
    result,
    lastReadAt,
    stale,
    refreshRunning,
    retryReads,
    askInstruction,
    onAbort,
    onDispatch,
    dismissOutcome,
  } = commands;

  const runningColumns = runningCommandColumns({
    reason,
    onReason: commands.setReason,
    abortingId,
    onAbort,
  });

  return (
    <Flex vertical gap={16}>
      <Card
        title={t('agents.running.title')}
        extra={
          <Space size={8}>
            <ReadStamp lastReadAt={lastReadAt} stale={stale} />
            <Button size="small" icon={<ReloadOutlined />} onClick={() => void refreshRunning()}>
              {t('common.refresh')}
            </Button>
          </Space>
        }
      >
        <Flex vertical gap={12}>
          <InlineFailures
            failures={[readFailures.running, readFailures.instruction]}
            onRetry={retryReads}
          />
          <Alert
            type="info"
            showIcon
            title={t('agents.freshness')}
            description={
              running === null
                ? undefined
                : t('agents.observedAt', {
                    at: when(running.observedAtEpochMillis),
                    beat: running.heartbeatIntervalMillis,
                  })
            }
          />
          {outcome !== null ? (
            <Alert
              type={outcome.outcome === 'aborting' ? 'success' : 'warning'}
              showIcon
              closable
              title={
                outcome.outcome === 'aborting' ? t('agents.abort.sent') : t('agents.abort.filed')
              }
              description={outcome.detail}
              onClose={dismissOutcome}
            />
          ) : null}
          {instruction !== null ? (
            <Space wrap>
              <Tag
                color={
                  instruction.state === 'DELIVERED'
                    ? 'green'
                    : instruction.state === 'EXPIRED'
                      ? 'red'
                      : 'orange'
                }
              >
                {t(instructionStateKey(instruction.state))}
              </Tag>
              <Button size="small" onClick={() => void askInstruction(instruction.commandId)}>
                {t('agents.instruction.askAgain')}
              </Button>
              {instruction.state === 'DELIVERED' ? (
                <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
                  {t('agents.instruction.deliveredCaveat')}
                </Typography.Text>
              ) : null}
            </Space>
          ) : null}
          <ReadableTable
            tableId="agent-running-commands"
            rowKey="commandId"
            size="small"
            pagination={false}
            columns={runningColumns}
            reading={running === null ? null : running.commands}
            unreadText={t(runningEmptyKey(null))}
            emptyText={t(runningEmptyKey(running))}
            scroll={{ x: 660 }}
          />
        </Flex>
      </Card>

      <MachineDispatchForm
        agentId={agent.id}
        dispatching={dispatching}
        result={result}
        onDispatch={onDispatch}
      />
    </Flex>
  );
}
