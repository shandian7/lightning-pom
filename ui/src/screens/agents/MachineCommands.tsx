import { ReloadOutlined, StopOutlined, ThunderboltOutlined } from '@ant-design/icons';
import {
  Alert,
  Button,
  Card,
  Flex,
  Form,
  Input,
  InputNumber,
  Popconfirm,
  Space,
  Tag,
  Typography,
} from 'antd';
import type { TableProps } from 'antd';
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
  type RunningCommand,
  type RunningCommandsPage,
} from '../../api/api';
import { isTerminal } from '../../api/runs';
import { when } from '../../utils/time';
import { t } from '../../i18n/i18n';
import { ReadableTable } from '../../components/ReadableTable';
import type { Reporter } from '../../components/FailureAlert';
import { IdentifierText } from '../../components/IdentifierText';
import { InlineFailures } from '../../components/InlineFailures';
import { FileRootSelect } from '../../components/selectors/domainSelectors';
import { escalatedFailure } from '../../components/failurePolicy';
import { Can } from '../../permissions/PermissionProvider';
import { ReadStamp, useLiveRefresh } from '../../hooks/useLiveRefresh';
import { ResultView } from './ResultView';
import { instructionStateKey, runningEmptyKey } from './runKeys';

/**
 * The command tab: the heartbeat mirror and the synchronous dispatch form. The two busy flags stay
 * separate - a short dispatch answer must not put the abort button into a loading state for the whole run.
 */
export function MachineCommands(props: { agent: Agent; report: Reporter }) {
  const { agent } = props;
  // The reporter is a fresh closure each render; the ref keeps the read callbacks from looping on it.
  const readReporter = useRef(props.report('machine'));
  readReporter.current = props.report('machine');
  // Abort, dispatch and the run poll are operations: their refusals keep going to the shell.
  const onWriteFailure = props.report('machine-write');
  const [running, setRunning] = useState<RunningCommandsPage | null>(null);
  const [readFailures, setReadFailures] = useState<{
    running?: Failure;
    instruction?: Failure;
  }>({});
  const readFailuresRef = useRef<{ running?: Failure; instruction?: Failure }>({});
  const noteReadFailure = useCallback((key: 'running' | 'instruction', failure: Failure | null) => {
    const next = { ...readFailuresRef.current };
    if (failure === null) {
      delete next[key];
    } else {
      next[key] = failure;
    }
    readFailuresRef.current = next;
    setReadFailures(next);
    readReporter.current(escalatedFailure(Object.values(next)));
  }, []);
  const [reason, setReason] = useState('');
  const [dispatching, setDispatching] = useState(false);
  // Which row's abort is in flight, so one abort does not put every row into a loading state.
  const [abortingId, setAbortingId] = useState<string | null>(null);
  const [outcome, setOutcome] = useState<AbortAnswer | null>(null);
  const [instruction, setInstruction] = useState<FiledInstruction | null>(null);
  const [result, setResult] = useState<CommandRun | null>(null);
  // The row whose filed stop the panel last asked about, so the inline retry re-asks that same row.
  const askedInstruction = useRef<string | null>(null);
  // The poll chain is self-scheduled, so it needs its own life: a tab switched away or a machine switched
  // underneath must stop the timer and stop writing into the new machine's view.
  const mounted = useRef(true);
  const liveAgent = useRef(agent.id);
  liveAgent.current = agent.id;
  const pollTimer = useRef<number | null>(null);
  const pendingPoll = useRef<{ runId: string; after: number } | null>(null);
  useEffect(() => {
    if (pollTimer.current !== null) {
      window.clearTimeout(pollTimer.current);
      pollTimer.current = null;
    }
    pendingPoll.current = null;
  }, [agent.id]);

  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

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
    readReporter.current(null);
  }, [agent.id]);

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

  const pollRun = useCallback(
    async (runId: string, after = 0) => {
      if (pollTimer.current !== null) {
        window.clearTimeout(pollTimer.current);
        pollTimer.current = null;
      }
      pendingPoll.current = null;
      const answer = await getCommandRun(agent.id, runId, after);
      if (!mounted.current || liveAgent.current !== agent.id) {
        return;
      }
      if (isFailure(answer)) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      setResult(answer);
      if (!isTerminal(answer.status)) {
        const last = answer.events.at(-1);
        const nextAfter = last ? last.sequence : after;
        pendingPoll.current = { runId, after: nextAfter };
        if (document.visibilityState === 'visible' && pollTimer.current === null) {
          pollTimer.current = window.setTimeout(() => {
            pollTimer.current = null;
            const pending = pendingPoll.current;
            pendingPoll.current = null;
            if (pending) void pollRun(pending.runId, pending.after);
          }, 1_000);
        }
      }
    },
    [agent.id, onWriteFailure],
  );

  useEffect(() => {
    const onVisibility = () => {
      if (
        document.visibilityState === 'visible' &&
        pendingPoll.current !== null &&
        pollTimer.current === null
      ) {
        const pending = pendingPoll.current;
        pendingPoll.current = null;
        void pollRun(pending.runId, pending.after);
      }
    };
    document.addEventListener('visibilitychange', onVisibility);
    return () => {
      document.removeEventListener('visibilitychange', onVisibility);
      if (pollTimer.current !== null) {
        window.clearTimeout(pollTimer.current);
      }
    };
  }, [pollRun]);

  const onDispatch = useCallback(
    async (values: {
      argv: string;
      rootId?: string;
      relativePath?: string;
      timeoutMillis: number;
      environment?: string;
    }) => {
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

  const runningColumns: TableProps<RunningCommand>['columns'] = [
    {
      title: t('common.commandId'),
      dataIndex: 'commandId',
      key: 'commandId',
      render: (id: string) => <IdentifierText id={id} copyable />,
    },
    {
      title: t('agents.running.firstReported'),
      dataIndex: 'firstReportedAtEpochMillis',
      key: 'firstReportedAt',
      render: when,
    },
    {
      title: t('agents.running.reported'),
      dataIndex: 'reportedAtEpochMillis',
      key: 'reportedAt',
      render: when,
    },
    {
      title: t('common.actions'),
      key: 'abort',
      render: (_: unknown, row: RunningCommand) => (
        <Can button="agents.abort">
          <Popconfirm
            title={t('agents.abortConfirm')}
            description={
              <Space orientation="vertical" size={4}>
                <Typography.Text type="secondary">{t('agents.abortConfirmBody')}</Typography.Text>
                <Input
                  placeholder={t('agents.abortReason')}
                  value={reason}
                  onChange={(e) => setReason(e.target.value)}
                  style={{ width: 260 }}
                />
              </Space>
            }
            okText={t('agents.abort')}
            cancelText={t('common.rethink')}
            okButtonProps={{ danger: true }}
            onConfirm={() => void onAbort(row.commandId)}
          >
            <Button
              size="small"
              danger
              icon={<StopOutlined />}
              loading={abortingId === row.commandId}
              disabled={abortingId !== null}
            >
              {t('agents.abort')}
            </Button>
          </Popconfirm>
        </Can>
      ),
    },
  ];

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
            onRetry={() => {
              void refreshRunning();
              const id = askedInstruction.current;
              if (id !== null && readFailures.instruction !== undefined) {
                void askInstruction(id);
              }
            }}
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
              onClose={() => {
                setOutcome(null);
                setInstruction(null);
              }}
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

      <Card
        title={t('agents.dispatch.title')}
        extra={<Tag icon={<ThunderboltOutlined />}>{t('agents.dispatch.sync')}</Tag>}
      >
        <Form layout="vertical" onFinish={onDispatch} disabled={dispatching}>
          <Form.Item
            name="argv"
            label={t('agents.dispatch.argv')}
            extra={t('agents.dispatch.argvExtra')}
            rules={[{ required: true, message: t('agents.dispatch.needArgv') }]}
          >
            <Input.TextArea rows={3} placeholder={'sleep\n60'} />
          </Form.Item>
          <Form.Item
            name="rootId"
            label={t('agents.dispatch.rootId')}
            extra={t('agents.dispatch.rootIdExtra')}
          >
            <FileRootSelect
              agentId={agent.id}
              ariaLabel={t('agents.dispatch.rootId')}
              placeholder={t('agents.dispatch.rootIdPlaceholder')}
              allowClear
            />
          </Form.Item>
          <Form.Item
            name="relativePath"
            label={t('agents.dispatch.relativePath')}
            extra={t('agents.dispatch.relativePathExtra')}
          >
            <Input placeholder={t('agents.dispatch.relativePathPlaceholder')} />
          </Form.Item>
          <Form.Item
            name="timeoutMillis"
            label={t('agents.dispatch.timeout')}
            initialValue={30000}
            rules={[{ required: true, message: t('agents.dispatch.needTimeout') }]}
          >
            <InputNumber min={1} max={600000} step={1000} style={{ width: 220 }} />
          </Form.Item>
          <Form.Item name="environment" label={t('agents.dispatch.environment')}>
            <Input.TextArea rows={2} placeholder={'LANG=zh_CN.UTF-8'} />
          </Form.Item>
          <Form.Item>
            <Can button="agents.dispatch">
              <Button type="primary" htmlType="submit" loading={dispatching}>
                {t('agents.dispatch.submit')}
              </Button>
            </Can>
          </Form.Item>
        </Form>
        {result !== null ? <ResultView result={result} /> : null}
      </Card>
    </Flex>
  );
}
