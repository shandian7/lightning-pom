import { CopyOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import {
  Alert,
  Button,
  Form,
  Input,
  InputNumber,
  Popconfirm,
  Select,
  Space,
  Tag,
  Typography,
} from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { ReadableTable } from '../../components/ReadableTable';
import { IdentifierText } from '../../components/IdentifierText';
import {
  createScriptTrigger,
  isFailure,
  isScriptFailure,
  listAgents,
  listScriptTriggers,
  revokeScriptTrigger,
  type Agent,
  type Failure,
  type Page,
  type ScriptTriggerState,
  type ScriptTriggerView,
  type ScriptView,
} from '../../api/api';
import { when } from '../../utils/time';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';

/**
 * The public doors a script owns, as the script page's 触发器 tab (M15-4).
 *
 * <p>Two facts drive the whole panel. The token is shown exactly once - creation is the only answer that ever
 * carries it - so the newly minted value stays in a dismissible alert with a copy button and is never part of
 * the list. And the target plus the parameter set are frozen at creation, which is what keeps a leaked token
 * from becoming an arbitrary command: the form collects them once, and the table then only reads them back.
 */
export function TriggersPanel(props: { script: ScriptView; report: Reporter }) {
  const onRead = props.report('script-triggers');
  // Minting and revoking a door are writes, but their refusals belong beside this panel; the shared hook
  // still escalates session-level failures to the shell.
  const writeFailure = useLocalWriteFailure(props.report, 'script-trigger-write');
  const [rows, setRows] = useState<Page<ScriptTriggerView> | null>(null);
  const [agents, setAgents] = useState<Agent[]>([]);
  const [readFailures, setReadFailures] = useState<{ triggers?: Failure; agents?: Failure }>({});
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState<string | null>(null);
  const [minted, setMinted] = useState<{ name: string; token: string } | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [form] = Form.useForm<TriggerForm>();

  const reload = useCallback(async () => {
    setLoading(true);
    const [triggerAnswer, agentAnswer] = await Promise.all([
      listScriptTriggers(props.script.id),
      listAgents(1, 200),
    ]);
    const failures: { triggers?: Failure; agents?: Failure } = {};
    if (isFailure(triggerAnswer)) {
      failures.triggers = triggerAnswer;
    } else {
      setRows(triggerAnswer);
    }
    if (isFailure(agentAnswer)) {
      failures.agents = agentAnswer;
    } else {
      setAgents(agentAnswer.records.filter((agent) => agent.revokedAtEpochMillis === null));
    }
    setReadFailures(failures);
    // The doors and the machine picker keep their refusals here; only a shell decision goes further.
    onRead(escalatedFailure(Object.values(failures)));
    setLoading(false);
  }, [onRead, props.script.id]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const onCreate = useCallback(
    async (values: TriggerForm) => {
      let variables: Record<string, string>;
      try {
        variables = parseVariables(values.variables ?? '');
      } catch (bad) {
        setFormError((bad as Error).message);
        return;
      }
      // A typo used to become `null` through JSON and quietly mint a trigger that never expires; the
      // operator's intent (an expiry) and the stored fact (none) diverged with no error anywhere.
      let expiresAtEpochMillis: number | undefined;
      if (values.expiresAt !== undefined && values.expiresAt.trim() !== '') {
        const ms = new Date(values.expiresAt).getTime();
        if (!Number.isFinite(ms)) {
          setFormError(t('scripts.triggers.expiresBad'));
          return;
        }
        expiresAtEpochMillis = ms;
      }
      setFormError(null);
      setBusy('create');
      const answer = await createScriptTrigger(props.script.id, {
        name: values.name,
        agentId: values.agentId,
        variables,
        minIntervalSeconds: values.minIntervalSeconds,
        expiresAtEpochMillis,
      });
      setBusy(null);
      if (isScriptFailure(answer)) {
        writeFailure.note(answer);
        return;
      }
      writeFailure.note(null);
      setMinted({ name: answer.trigger.name, token: answer.token });
      setNotice(t('scripts.triggers.created', { name: answer.trigger.name }));
      form.resetFields();
      void reload();
    },
    [form, writeFailure.note, props.script.id, reload],
  );

  const onRevoke = useCallback(
    async (trigger: ScriptTriggerView) => {
      setBusy(`revoke:${trigger.id}`);
      const answer = await revokeScriptTrigger(props.script.id, trigger.id);
      setBusy(null);
      if (isScriptFailure(answer)) {
        writeFailure.note(answer);
        return;
      }
      writeFailure.note(null);
      setNotice(
        t(answer.revoked ? 'scripts.triggers.revoked' : 'scripts.triggers.alreadyRevoked', {
          name: trigger.name,
        }),
      );
      void reload();
    },
    [writeFailure.note, props.script.id, reload],
  );

  const columns: TableProps<ScriptTriggerView>['columns'] = useMemo(
    () => [
      { title: t('common.name'), dataIndex: 'name', key: 'name', width: 160 },
      {
        title: t('scripts.triggers.prefix'),
        dataIndex: 'tokenPrefix',
        key: 'tokenPrefix',
        width: 140,
        render: (value: string) => <Typography.Text code>{value}…</Typography.Text>,
      },
      {
        title: t('scripts.triggers.agent'),
        dataIndex: 'agentId',
        key: 'agentId',
        width: 200,
        render: (id: string) => (
          <IdentifierText id={id} label={agents?.find((agent) => agent.id === id)?.name} copyable />
        ),
      },
      // ux-allow UX005: StateTag renders the translated trigger state
      {
        title: t('common.status'),
        dataIndex: 'state',
        key: 'state',
        width: 110,
        render: (value: ScriptTriggerState) => <StateTag state={value} />,
      },
      {
        title: t('scripts.triggers.interval'),
        dataIndex: 'minIntervalSeconds',
        key: 'minIntervalSeconds',
        width: 120,
        render: (value: number) => t('scripts.triggers.intervalValue', { count: value }),
      },
      {
        title: t('scripts.triggers.lastUsedAt'),
        dataIndex: 'lastUsedAtEpochMillis',
        key: 'lastUsedAt',
        width: 180,
        render: (value: string | null) => (value === null ? t('common.empty') : when(value)),
      },
      {
        title: t('common.actions'),
        key: 'actions',
        width: 110,
        render: (_: unknown, trigger: ScriptTriggerView) =>
          trigger.state === 'REVOKED' ? null : (
            <Popconfirm
              title={t('scripts.triggers.revokeConfirmTitle')}
              description={t('scripts.triggers.revokeConfirmBody')}
              okText={t('scripts.triggers.revoke')}
              cancelText={t('common.rethink')}
              onConfirm={() => void onRevoke(trigger)}
            >
              <Button size="small" danger loading={busy === `revoke:${trigger.id}`}>
                {t('scripts.triggers.revoke')}
              </Button>
            </Popconfirm>
          ),
      },
    ],
    [t, agents, when, onRevoke, busy],
  );

  return (
    <Space orientation="vertical" size={16} style={{ width: '100%' }}>
      <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-0)' }}>
        {t('scripts.triggers.explainer')}
      </Typography.Paragraph>

      {minted !== null ? (
        <Alert
          type="warning"
          showIcon
          closable
          title={t('scripts.triggers.tokenTitle', { name: minted.name })}
          description={
            <Space orientation="vertical" size={8} style={{ width: '100%' }}>
              <Typography.Text code copyable>
                {minted.token}
              </Typography.Text>
              <Space size={8}>
                <Button
                  size="small"
                  icon={<CopyOutlined />}
                  onClick={() => {
                    void navigator.clipboard?.writeText(minted.token);
                  }}
                >
                  {t('scripts.triggers.copy')}
                </Button>
                <Typography.Text type="secondary">
                  {t('scripts.triggers.tokenHint')}
                </Typography.Text>
              </Space>
            </Space>
          }
          onClose={() => setMinted(null)}
        />
      ) : null}

      {notice !== null ? (
        <Alert type="success" showIcon closable title={notice} onClose={() => setNotice(null)} />
      ) : null}

      {formError !== null ? (
        <Alert
          type="error"
          showIcon
          closable
          title={formError}
          onClose={() => setFormError(null)}
        />
      ) : null}

      <LocalWriteFailure failure={writeFailure.failure} onClose={writeFailure.clear} />

      <Space size={8}>
        <Button
          size="small"
          icon={<ReloadOutlined />}
          loading={loading}
          onClick={() => void reload()}
        >
          {t('common.refresh')}
        </Button>
      </Space>

      <InlineFailures
        failures={[readFailures.triggers, readFailures.agents]}
        onRetry={() => void reload()}
      />

      <ReadableTable
        tableId="script-triggers"
        rowKey="id"
        size="small"
        pagination={false}
        tableLayout="fixed"
        scroll={{ x: 860 }}
        columns={columns}
        loading={loading && rows === null}
        reading={rows?.records ?? null}
        unreadText={t('scripts.triggers.unread')}
        emptyText={t('scripts.triggers.empty')}
      />

      <Form form={form} layout="vertical" onFinish={onCreate} disabled={busy === 'create'}>
        <h3 className="lp-section-title">{t('scripts.triggers.create')}</h3>
        <Form.Item
          name="name"
          label={t('common.name')}
          rules={[
            { required: true, message: t('scripts.triggers.needName') },
            { max: 64, message: t('scripts.triggers.nameTooLong') },
          ]}
        >
          <Input />
        </Form.Item>
        <Form.Item
          name="agentId"
          label={t('scripts.triggers.agent')}
          rules={[{ required: true, message: t('scripts.triggers.needAgent') }]}
        >
          <Select
            showSearch
            optionFilterProp="label"
            options={agents.map((agent) => ({ value: agent.id, label: agent.name }))}
            placeholder={t('scripts.triggers.agentPlaceholder')}
          />
        </Form.Item>
        <Form.Item name="variables" label={t('scripts.triggers.variables')}>
          <Input.TextArea rows={4} spellCheck={false} placeholder={'env=prod'} />
        </Form.Item>
        <Typography.Paragraph type="secondary">
          {t('scripts.triggers.variablesHint')}
        </Typography.Paragraph>
        <Form.Item
          name="minIntervalSeconds"
          label={t('scripts.triggers.interval')}
          initialValue={60}
          rules={[
            { type: 'number', min: 0, max: 86_400, message: t('scripts.triggers.intervalRange') },
          ]}
        >
          <InputNumber min={0} max={86_400} style={{ width: 200 }} />
        </Form.Item>
        <Form.Item name="expiresAt" label={t('scripts.triggers.expiresAt')}>
          <Input placeholder="2026-12-31T00:00:00Z" />
        </Form.Item>
        <Typography.Paragraph type="secondary">
          {t('scripts.triggers.expiresHint')}
        </Typography.Paragraph>
        <Form.Item style={{ marginBottom: 'var(--lp-space-0)' }}>
          {/* A trigger is a script-library write, the same action the library's own create button carries. */}
          <Can button="scripts.create">
            <Button
              type="primary"
              htmlType="submit"
              icon={<PlusOutlined />}
              loading={busy === 'create'}
            >
              {t('scripts.triggers.create')}
            </Button>
          </Can>
        </Form.Item>
      </Form>
    </Space>
  );
}

function StateTag(props: { state: ScriptTriggerState }) {
  const colour =
    props.state === 'ACTIVE' ? 'green' : props.state === 'EXPIRED' ? 'orange' : undefined;
  const label = {
    ACTIVE: t('scripts.triggers.state.active'),
    EXPIRED: t('scripts.triggers.state.expired'),
    REVOKED: t('scripts.triggers.state.revoked'),
  }[props.state];
  return <Tag color={colour}>{label}</Tag>;
}

/**
 * One {@code name=value} per line. The parser refuses a line without a name rather than skipping it: a typo
 * that silently dropped a parameter would leave a door running with a value nobody meant to send.
 */
function parseVariables(text: string): Record<string, string> {
  const out: Record<string, string> = {};
  for (const raw of text.split('\n')) {
    const line = raw.trim();
    if (line === '') {
      continue;
    }
    const split = line.indexOf('=');
    if (split <= 0) {
      throw new Error(t('scripts.triggers.variablesBad', { line }));
    }
    const name = line.slice(0, split).trim();
    const value = line.slice(split + 1);
    if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(name)) {
      throw new Error(t('scripts.triggers.variablesBad', { line }));
    }
    out[name] = value;
  }
  return out;
}

type TriggerForm = {
  name: string;
  agentId: string;
  variables?: string;
  minIntervalSeconds?: number;
  expiresAt?: string;
};
