import { PlayCircleOutlined } from '@ant-design/icons';
import {
  Button,
  Card,
  Descriptions,
  Form,
  Input,
  InputNumber,
  Select,
  Space,
  Tag,
  Typography,
} from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  isFailure,
  listAgents,
  runScript,
  getScriptRun,
  type Agent,
  type CommandRun,
  type Failure,
  type ScriptView,
} from '../../api/api';
import { isTerminal } from '../../api/runs';
import { when } from '../../utils/time';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { t, type MessageKey } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import { BODY_STYLE, COMMAND_RUN_STATUS_COLOR } from './constants';

type RunForm = {
  variables?: string;
  secretRefs?: string;
  timeoutMillis: number;
};

type ParsedPairs = { values: Record<string, string> } | { badLine: string };

/** The same KEY=VALUE shape the command screen uses: the first '=' splits, and an empty key is refused. */
function parsePairs(text: string | undefined): ParsedPairs {
  const values: Record<string, string> = {};
  for (const line of (text ?? '').split('\n').filter((value) => value.length > 0)) {
    const at = line.indexOf('=');
    if (at <= 0) {
      return { badLine: line };
    }
    values[line.slice(0, at)] = line.slice(at + 1);
  }
  return { values };
}

/**
 * One script's run form, as the script page's 运行 tab. This used to be a drawer off the library row; on the
 * object page it is the place the dispatch is prepared, and the result stays on the same tab rather than
 * floating over the list.
 */
export function RunPanel(props: { script: ScriptView; report: Reporter; onRan: () => void }) {
  const onAgentsFailure = props.report('script-agents');
  const onRunFailure = props.report('script-run');

  const [agents, setAgents] = useState<Agent[] | null>(null);
  const [agentsUnread, setAgentsUnread] = useState(false);
  const [agentsAttempt, setAgentsAttempt] = useState(0);
  const [readFailures, setReadFailures] = useState<{ agents?: Failure }>({});
  const [agentId, setAgentId] = useState<string | null>(null);
  const [executing, setExecuting] = useState(false);
  const [result, setResult] = useState<CommandRun | null>(null);
  const [form] = Form.useForm<RunForm>();

  useEffect(() => {
    let live = true;
    listAgents().then((answer) => {
      if (!live) {
        return;
      }
      if (isFailure(answer)) {
        setReadFailures({ agents: answer });
        setAgents([]);
        setAgentsUnread(true);
        onAgentsFailure(escalatedFailure([answer]));
        return;
      }
      setReadFailures({});
      onAgentsFailure(null);
      setAgents(answer.records);
      // No silent default: the first unreleased machine used to be picked for the operator, and submitting
      // the form ran the script on it. The target is a decision, so it starts as none.
      setAgentId(null);
    });
    return () => {
      live = false;
    };
  }, [onAgentsFailure, agentsAttempt]);

  const localFailure = useCallback(
    (key: 'scripts.badLine' | 'scripts.runNeedsAgent', detail?: string) => {
      onRunFailure({
        kind: 'unknown',
        code: null,
        message: { key },
        detail: detail === undefined ? { key: 'common.noRequestSent' } : { text: detail },
      });
    },
    [onRunFailure],
  );

  // The poll chain outlives a render, so it carries its own life: leaving the tab or opening another
  // script must stop the timer rather than keep writing into the panel that replaced this one.
  const mounted = useRef(true);
  const pollTimer = useRef<number | null>(null);
  const pendingPoll = useRef<{ runId: string; after: number } | null>(null);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  const pollRun = useCallback(
    async (runId: string, after = 0) => {
      if (pollTimer.current !== null) {
        window.clearTimeout(pollTimer.current);
        pollTimer.current = null;
      }
      pendingPoll.current = null;
      const answer = await getScriptRun(props.script.id, runId, after);
      if (!mounted.current) {
        return;
      }
      if (isFailure(answer)) {
        onRunFailure(answer);
        return;
      }
      onRunFailure(null);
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
    [onRunFailure, props.script.id],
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

  const onSubmit = useCallback(
    async (values: RunForm) => {
      if (agentId === null) {
        localFailure('scripts.runNeedsAgent');
        return;
      }
      form.setFields([
        { name: 'variables', errors: [] },
        { name: 'secretRefs', errors: [] },
      ]);
      const variables = parsePairs(values.variables);
      if ('badLine' in variables) {
        // The bad pair is marked where it was typed: a global banner above the form leaves the operator
        // scanning two text areas to find the line the sentence is about.
        form.setFields([
          {
            name: 'variables',
            errors: [`${t('scripts.badLine')}：${variables.badLine}`],
          },
        ]);
        return;
      }
      const secretRefs = parsePairs(values.secretRefs);
      if ('badLine' in secretRefs) {
        form.setFields([
          {
            name: 'secretRefs',
            errors: [`${t('scripts.badLine')}：${secretRefs.badLine}`],
          },
        ]);
        return;
      }
      setExecuting(true);
      const answer = await runScript(props.script.id, {
        agentId,
        variables: Object.keys(variables.values).length > 0 ? variables.values : undefined,
        secretRefs: Object.keys(secretRefs.values).length > 0 ? secretRefs.values : undefined,
        timeoutMillis: values.timeoutMillis,
      });
      setExecuting(false);
      if (isFailure(answer)) {
        onRunFailure(answer);
        return;
      }
      onRunFailure(null);
      void pollRun(answer.runId);
      props.onRan();
    },
    [agentId, form, localFailure, onRunFailure, pollRun, props],
  );

  return (
    <Space orientation="vertical" size={16} style={{ width: '100%' }}>
      <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-0)' }}>
        {t(props.script.kind === 'ARGV' ? 'scripts.runArgvHint' : 'scripts.runBodyHint')}
      </Typography.Paragraph>
      <pre style={{ ...BODY_STYLE, maxHeight: 180 }}>{props.script.body}</pre>

      <InlineFailures
        failures={[readFailures.agents]}
        onRetry={() => setAgentsAttempt((value) => value + 1)}
      />

      <Form
        form={form}
        layout="vertical"
        onFinish={onSubmit}
        disabled={executing}
        initialValues={{ timeoutMillis: 60_000 }}
      >
        <Form.Item label={t('scripts.pickAgent')} required>
          <Select
            aria-label={t('scripts.pickAgent')}
            style={{ width: '100%' }}
            value={agentId ?? undefined}
            onChange={(value) => setAgentId(value)}
            loading={agents === null}
            placeholder={t('scripts.pickAgent')}
            options={(agents ?? []).map((agent) => ({
              value: agent.id,
              label:
                agent.revokedAtEpochMillis !== null
                  ? t('transfers.revokedOption', { name: agent.name })
                  : agent.name,
              disabled: agent.revokedAtEpochMillis !== null,
            }))}
          />
          {agentsUnread ? (
            <Typography.Text type="warning">{t('scripts.agentUnread')}</Typography.Text>
          ) : (agents?.every((agent) => agent.revokedAtEpochMillis !== null) ?? false) ? (
            <Typography.Text type="warning">{t('scripts.runNoAgents')}</Typography.Text>
          ) : null}
        </Form.Item>
        {agentId === null ? null : (
          <Typography.Text type="secondary" style={{ marginTop: -12, display: 'block' }}>
            {t('scripts.runTarget', {
              name: agents?.find((agent) => agent.id === agentId)?.name ?? agentId,
            })}
          </Typography.Text>
        )}
        <Form.Item name="variables" label={t('scripts.variables')}>
          <Input.TextArea rows={3} spellCheck={false} placeholder={t('scripts.variablesExample')} />
        </Form.Item>
        <Typography.Paragraph type="secondary" style={{ marginTop: -12 }}>
          {t('scripts.variablesHint')}
        </Typography.Paragraph>
        <Form.Item name="secretRefs" label={t('scripts.secretRefs')}>
          <Input.TextArea
            rows={3}
            spellCheck={false}
            placeholder={t('scripts.secretRefsExample')}
          />
        </Form.Item>
        <Typography.Paragraph type="secondary" style={{ marginTop: -12 }}>
          {t('scripts.secretRefsHint')}
        </Typography.Paragraph>
        <Form.Item
          name="timeoutMillis"
          label={t('scripts.timeout')}
          rules={[
            { required: true, message: t('scripts.needTimeout') },
            {
              type: 'number',
              min: 1,
              max: 600_000,
              message: t('scripts.timeoutRange'),
            },
          ]}
        >
          <InputNumber min={1} max={600_000} style={{ width: 240 }} />
        </Form.Item>
        <Form.Item style={{ marginBottom: 'var(--lp-space-0)' }}>
          {/* Running a script dispatches a command on a machine, so the same door that guards the machine
              console guards this form's submit. The gate wraps a single control: a form item injects its
              value into one child, and a fragment in between would swallow that. */}
          <Can button="agents.dispatch">
            <Button
              type="primary"
              htmlType="submit"
              loading={executing}
              icon={<PlayCircleOutlined />}
            >
              {t('scripts.runSubmit')}
            </Button>
          </Can>
        </Form.Item>
        <Tag style={{ marginInlineStart: 8 }}>{t('scripts.runSync')}</Tag>
      </Form>

      {result !== null ? (
        <Card
          size="small"
          title={t('result.title')}
          extra={
            <Tag color={COMMAND_RUN_STATUS_COLOR[result.status]}>
              {t(`scripts.status.${result.status}` as MessageKey)}
            </Tag>
          }
        >
          <Descriptions column={1} size="small">
            <Descriptions.Item label={t('scripts.result.runId')}>
              <Typography.Text code copyable={{ text: result.runId }}>
                {result.runId}
              </Typography.Text>
            </Descriptions.Item>
            <Descriptions.Item label={t('common.commandId')}>
              <Typography.Text code copyable={{ text: result.commandId }}>
                {result.commandId}
              </Typography.Text>
            </Descriptions.Item>
            <Descriptions.Item label={t('result.exitCode')}>
              {result.exitCode === null ? t('result.exitNull') : result.exitCode}
            </Descriptions.Item>
            <Descriptions.Item label={t('result.flags')}>
              <Space size={4} wrap>
                {result.status === 'TIMED_OUT' ? (
                  <Tag color="warning">{t('result.timedOut')}</Tag>
                ) : null}
                {result.truncated ? <Tag color="warning">{t('result.truncated')}</Tag> : null}
                {result.outputIncomplete ? (
                  <Tag color="warning">{t('result.outputIncomplete')}</Tag>
                ) : null}
                {result.status !== 'TIMED_OUT' && !result.truncated && !result.outputIncomplete ? (
                  <Tag color="green">{t('result.complete')}</Tag>
                ) : null}
              </Space>
            </Descriptions.Item>
            <Descriptions.Item label={t('result.stdout')}>
              <Typography.Text code copyable={{ text: result.stdoutSha256 ?? '' }}>
                {result.stdoutSha256 ?? '—'}
              </Typography.Text>{' '}
              <Typography.Text type="secondary">
                {t('common.bytes')} {result.stdoutBytes}
              </Typography.Text>
            </Descriptions.Item>
            <Descriptions.Item label={t('result.stderr')}>
              <Typography.Text code copyable={{ text: result.stderrSha256 ?? '' }}>
                {result.stderrSha256 ?? '—'}
              </Typography.Text>{' '}
              <Typography.Text type="secondary">
                {t('common.bytes')} {result.stderrBytes}
              </Typography.Text>
            </Descriptions.Item>
            <Descriptions.Item label={t('scripts.history.startedAt')}>
              {when(result.createdAtEpochMillis)}
            </Descriptions.Item>
          </Descriptions>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-0)' }}>
            {t('result.explainer')}
          </Typography.Paragraph>
        </Card>
      ) : null}
    </Space>
  );
}
