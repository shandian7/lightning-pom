import { ReloadOutlined, StopOutlined } from '@ant-design/icons';
import {
  Alert,
  Button,
  Drawer,
  Empty,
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
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  cancelCommandBatch,
  DEFAULT_PAGE_SIZE,
  dispatchCommandBatch,
  getCommandBatch,
  isFailure,
  listCommandBatches,
  listScripts,
  type Agent,
  type CommandBatchDispatch,
  type CommandBatchTarget,
  type CommandBatchView,
  type Page,
  type ScriptView,
} from '../../api/api';
import { when } from '../../utils/time';
import type { Reporter } from '../../components/FailureAlert';
import { ReadableTable } from '../../components/ReadableTable';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { EnumTag } from '../../components/EnumTag';
import { IdentifierText } from '../../components/IdentifierText';
import { AssetSelect } from '../../components/selectors/domainSelectors';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { PageBar } from '../../components/PageBar';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';

/**
 * The batch fan-out's operator surface: pick the machines in the list, pick one script template, set the
 * recorded concurrency and the timeout, and read the batch as per-target states. The drawer owns two
 * readings - the batch just dispatched (polled while it runs) and the history list - and never pretends a
 * cancelled batch stopped the commands that were already running.
 */

type DispatchForm = {
  scriptId: string;
  concurrency: number;
  timeoutMinutes: number;
  variables?: Array<{ name: string; value: string }>;
  secrets?: Array<{ name: string; assetId: string }>;
};

function toRecord(
  entries: Array<{ name?: string; value?: string }> | undefined,
): Record<string, string> {
  const out: Record<string, string> = {};
  for (const entry of entries ?? []) {
    const name = entry.name?.trim();
    if (name) {
      out[name] = entry.value ?? '';
    }
  }
  return out;
}

function secretRecord(
  entries: Array<{ name?: string; assetId?: string }> | undefined,
): Record<string, string> {
  const out: Record<string, string> = {};
  for (const entry of entries ?? []) {
    const name = entry.name?.trim();
    if (name) {
      out[name] = entry.assetId?.trim() ?? '';
    }
  }
  return out;
}

/**
 * The request the drawer sends, as a pure function: the selected machines become their ids and the
 * operator's minutes become the milliseconds the backend bounds. Exported so the shape can be asked
 * without driving the antd form.
 */
export function buildBatchDispatch(agents: Agent[], values: DispatchForm): CommandBatchDispatch {
  const variables = toRecord(values.variables);
  const secretRefs = secretRecord(values.secrets);
  return {
    scriptId: values.scriptId,
    agentIds: agents.map((agent) => agent.id),
    concurrency: values.concurrency,
    timeoutMillis: values.timeoutMinutes * 60_000,
    // Omitted rather than empty: the backend distinguishes "no variables" from a malformed map only by not
    // receiving one, and an empty object would be an operator saying something they did not say.
    ...(Object.keys(variables).length > 0 ? { variables } : {}),
    ...(Object.keys(secretRefs).length > 0 ? { secretRefs } : {}),
  };
}

/** Only the fields dispatch reads participate in the draft comparison. */
function dispatchSnapshot(values: Partial<DispatchForm> | undefined): string {
  return JSON.stringify({
    scriptId: values?.scriptId ?? '',
    concurrency: values?.concurrency === undefined ? 4 : values.concurrency,
    timeoutMinutes: values?.timeoutMinutes === undefined ? 5 : values.timeoutMinutes,
    variables: values?.variables ?? [],
    secrets: values?.secrets ?? [],
  });
}

const INITIAL_DISPATCH_SNAPSHOT = dispatchSnapshot(undefined);

export function BatchDrawer(props: {
  open: boolean;
  agents: Agent[];
  /** Drops one machine from the parent's selection; without it the list is read-only. */
  onRemoveAgent?: (agentId: string) => void;
  onClose: () => void;
  report: Reporter;
}) {
  const onFailure = props.report('batch');
  const writeFailure = useLocalWriteFailure(props.report, 'batch-write');
  // The reporter is a fresh closure on every render in the host component, so an effect that lists it as a
  // dependency re-runs the load on each reading and never settles. The callback is read through a ref
  // instead: the load still happens once per open, and a new reporter is picked up without re-triggering it.
  const onFailureRef = useRef(onFailure);
  onFailureRef.current = onFailure;
  const [form] = Form.useForm<DispatchForm>();
  const watched = Form.useWatch([], form);
  const [savedSnapshot, setSavedSnapshot] = useState(INITIAL_DISPATCH_SNAPSHOT);
  const dirty = props.open && dispatchSnapshot(watched) !== savedSnapshot;
  const requestClose = useDirtyClose(dirty, props.onClose);
  const [scripts, setScripts] = useState<ScriptView[] | null>(null);
  const [batch, setBatch] = useState<CommandBatchView | null>(null);
  const batchIdRef = useRef<string | null>(null);
  batchIdRef.current = batch?.id ?? null;
  const [history, setHistory] = useState<Page<CommandBatchView> | null>(null);
  const [dispatching, setDispatching] = useState(false);
  const [cancelling, setCancelling] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);

  const reloadHistory = useCallback(async (current = 1, size = DEFAULT_PAGE_SIZE) => {
    const answer = await listCommandBatches(current, size);
    if (isFailure(answer)) {
      onFailureRef.current(answer);
      return false;
    }
    onFailureRef.current(null);
    setHistory(answer);
    return true;
  }, []);

  useEffect(() => {
    if (!props.open) {
      return;
    }
    form.resetFields();
    setSavedSnapshot(INITIAL_DISPATCH_SNAPSHOT);
    writeFailure.clear();
    setBatch(null);
    setNotice(null);
    void reloadHistory();
    void (async () => {
      const answer = await listScripts(1, 200);
      if (isFailure(answer)) {
        onFailureRef.current(answer);
        return;
      }
      onFailureRef.current(null);
      setScripts(answer.records);
    })();
  }, [form, props.open, reloadHistory, writeFailure.clear]);

  // The running batch is polled, not streamed: the same one-second cadence the single-command result uses.
  const batchId = batch?.id ?? null;
  const batchStatus = batch?.status ?? null;
  useEffect(() => {
    if (!props.open || batchId === null || batchStatus !== 'RUNNING') {
      return;
    }
    let cancelled = false;
    let reading = false;
    let timer: number | null = null;
    const clearTimer = () => {
      if (timer !== null) {
        window.clearTimeout(timer);
        timer = null;
      }
    };
    const schedule = () => {
      if (!cancelled) {
        timer = window.setTimeout(() => {
          timer = null;
          void poll();
        }, 1_000);
      }
    };
    const poll = async () => {
      if (cancelled || reading || !props.open || document.visibilityState !== 'visible') {
        return;
      }
      reading = true;
      let retry = true;
      try {
        const answer = await getCommandBatch(batchId);
        if (cancelled || !props.open || batchIdRef.current !== batchId) {
          return;
        }
        if (answer === null || isFailure(answer)) {
          return;
        }
        setBatch(answer);
        retry = answer.status === 'RUNNING';
      } finally {
        reading = false;
        if (retry && !cancelled) {
          schedule();
        }
      }
    };
    const onVisibility = () => {
      if (document.visibilityState === 'visible') {
        clearTimer();
        if (!reading) {
          void poll();
        }
      } else {
        clearTimer();
      }
    };

    document.addEventListener('visibilitychange', onVisibility);
    schedule();
    return () => {
      cancelled = true;
      clearTimer();
      document.removeEventListener('visibilitychange', onVisibility);
    };
  }, [batchId, batchStatus, props.open]);

  const onDispatch = useCallback(
    async (values: DispatchForm) => {
      setDispatching(true);
      const answer = await dispatchCommandBatch(buildBatchDispatch(props.agents, values));
      setDispatching(false);
      if (isFailure(answer)) {
        writeFailure.note(answer);
        return;
      }
      writeFailure.note(null);
      setSavedSnapshot(dispatchSnapshot(values));
      const view = await getCommandBatch(answer.id);
      if (view === null || isFailure(view)) {
        if (view !== null) {
          writeFailure.note(view);
        }
        return;
      }
      setBatch(view);
      setNotice(t('batch.dispatched', { id: answer.id.slice(0, 8) }));
      void reloadHistory();
    },
    [props.agents, reloadHistory, writeFailure.note],
  );

  const onCancel = useCallback(async () => {
    if (batch === null) {
      return;
    }
    setCancelling(true);
    const answer = await cancelCommandBatch(batch.id);
    setCancelling(false);
    if (answer === null || isFailure(answer)) {
      if (answer !== null) {
        writeFailure.note(answer);
      }
      return;
    }
    writeFailure.note(null);
    setBatch(answer);
    setNotice(t('batch.cancelRequested'));
    void reloadHistory();
  }, [batch, reloadHistory, writeFailure.note]);

  const openBatch = useCallback(async (id: string) => {
    const answer = await getCommandBatch(id);
    if (answer === null || isFailure(answer)) {
      if (answer !== null) {
        onFailureRef.current(answer);
      }
      return;
    }
    onFailureRef.current(null);
    setBatch(answer);
  }, []);

  const targetColumns: TableProps<CommandBatchTarget>['columns'] = [
    {
      title: t('batch.targetAgent'),
      dataIndex: 'agentId',
      key: 'agentId',
      render: (id: string) => (
        <IdentifierText
          id={id}
          label={props.agents.find((agent) => agent.id === id)?.name}
          copyable
        />
      ),
    },
    {
      title: t('batch.targetState'),
      dataIndex: 'state',
      key: 'state',
      render: (state: string) => <EnumTag domain="batchTargetState" value={state} />,
    },
    {
      title: t('batch.targetError'),
      dataIndex: 'error',
      key: 'error',
      render: (error: string | null) => error ?? '—',
    },
  ];

  const historyColumns: TableProps<CommandBatchView>['columns'] = [
    {
      title: t('batch.column.id'),
      dataIndex: 'id',
      key: 'id',
      render: (id: string) => <IdentifierText id={id} copyable />,
    },
    {
      title: t('batch.column.status'),
      dataIndex: 'status',
      key: 'status',
      render: (status: string) => <EnumTag domain="batchStatus" value={status} />,
    },
    {
      title: t('batch.column.targets'),
      dataIndex: 'targetCount',
      key: 'targetCount',
    },
    {
      title: t('batch.column.concurrency'),
      dataIndex: 'concurrency',
      key: 'concurrency',
    },
    {
      title: t('batch.column.variables'),
      key: 'variables',
      render: (_: unknown, row: CommandBatchView) =>
        `${row.variableCount ?? 0}/${row.secretCount ?? 0}`,
    },
    {
      title: t('batch.column.createdAt'),
      dataIndex: 'createdAtEpochMillis',
      key: 'createdAt',
      render: when,
    },
    {
      title: t('common.actions'),
      key: 'open',
      render: (_: unknown, row: CommandBatchView) => (
        <Button size="small" onClick={() => void openBatch(row.id)}>
          {t('batch.view')}
        </Button>
      ),
    },
  ];

  return (
    <Drawer
      open={props.open}
      onClose={requestClose}
      size={720}
      title={t('batch.title', { count: props.agents.length })}
    >
      <LocalWriteFailure failure={writeFailure.failure} onClose={writeFailure.clear} />
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        {notice !== null ? (
          <Alert type="info" showIcon closable title={notice} onClose={() => setNotice(null)} />
        ) : null}

        {/* Who receives the script is the one thing this form used to leave out: the title carried a count
            and nothing named the machines, so a stale selection could not be noticed before submitting. */}
        <Alert
          type="info"
          showIcon
          title={t('batch.targetsTitle', { count: props.agents.length })}
          description={
            <Space orientation="vertical" size={4}>
              <Space size={[4, 4]} wrap>
                {props.agents.map((agent) => (
                  <Tag
                    key={agent.id}
                    closable={props.onRemoveAgent !== undefined}
                    onClose={(event) => {
                      event.preventDefault();
                      props.onRemoveAgent?.(agent.id);
                    }}
                  >
                    {agent.name}
                  </Tag>
                ))}
              </Space>
              {props.onRemoveAgent === undefined ? null : (
                <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
                  {t('batch.targetsHint')}
                </Typography.Text>
              )}
            </Space>
          }
        />

        <Form form={form} layout="vertical" onFinish={onDispatch} disabled={dispatching}>
          <Form.Item name="scriptId" label={t('batch.script')} rules={[{ required: true }]}>
            <Select
              placeholder={t('batch.scriptPlaceholder')}
              options={(scripts ?? []).map((script) => ({
                value: script.id,
                label: `${script.name}（${script.kind}）`,
              }))}
            />
          </Form.Item>
          <Form.Item
            name="concurrency"
            label={t('batch.concurrency')}
            initialValue={4}
            extra={t('batch.concurrencyExtra')}
          >
            <InputNumber min={1} max={10} step={1} style={{ width: 160 }} />
          </Form.Item>
          <Form.Item name="timeoutMinutes" label={t('batch.timeoutMinutes')} initialValue={5}>
            <InputNumber min={1} max={30} step={1} style={{ width: 160 }} />
          </Form.Item>
          <Form.Item label={t('batch.variables')} extra={t('batch.variablesExtra')}>
            <Form.List name="variables">
              {(fields, { add, remove }) => (
                <Space orientation="vertical" size={4} style={{ width: '100%' }}>
                  {fields.map((field) => (
                    <Space key={field.key} align="baseline" style={{ width: '100%' }}>
                      <Form.Item
                        name={[field.name, 'name']}
                        rules={[{ required: true }, { pattern: /^[A-Za-z_][A-Za-z0-9_]*$/ }]}
                        style={{ marginBottom: 'var(--lp-space-0)' }}
                      >
                        <Input placeholder="NAME" style={{ width: 160 }} />
                      </Form.Item>
                      <Form.Item
                        name={[field.name, 'value']}
                        rules={[{ required: true }]}
                        style={{ marginBottom: 'var(--lp-space-0)' }}
                      >
                        <Input placeholder={t('batch.variableValue')} style={{ width: 260 }} />
                      </Form.Item>
                      <Button size="small" onClick={() => remove(field.name)}>
                        {t('batch.remove')}
                      </Button>
                    </Space>
                  ))}
                  <Button size="small" onClick={() => add({ name: '', value: '' })}>
                    {t('batch.addVariable')}
                  </Button>
                </Space>
              )}
            </Form.List>
          </Form.Item>
          <Form.Item label={t('batch.secretRefs')} extra={t('batch.secretRefsExtra')}>
            <Form.List name="secrets">
              {(fields, { add, remove }) => (
                <Space orientation="vertical" size={4} style={{ width: '100%' }}>
                  {fields.map((field) => (
                    <Space key={field.key} align="baseline" style={{ width: '100%' }}>
                      <Form.Item
                        name={[field.name, 'name']}
                        rules={[{ required: true }, { pattern: /^[A-Za-z_][A-Za-z0-9_]*$/ }]}
                        style={{ marginBottom: 'var(--lp-space-0)' }}
                      >
                        <Input placeholder="NAME" style={{ width: 160 }} />
                      </Form.Item>
                      <Form.Item
                        name={[field.name, 'assetId']}
                        rules={[{ required: true }]}
                        style={{ marginBottom: 'var(--lp-space-0)' }}
                      >
                        <AssetSelect
                          ariaLabel={t('batch.assetId')}
                          placeholder={t('batch.assetId')}
                          style={{ width: 260 }}
                        />
                      </Form.Item>
                      <Button size="small" onClick={() => remove(field.name)}>
                        {t('batch.remove')}
                      </Button>
                    </Space>
                  ))}
                  <Button size="small" onClick={() => add({ name: '', assetId: '' })}>
                    {t('batch.addSecret')}
                  </Button>
                </Space>
              )}
            </Form.List>
          </Form.Item>
          <Form.Item>
            <Can button="agents.dispatch">
              <Button type="primary" htmlType="submit" loading={dispatching}>
                {t('batch.submit')}
              </Button>
            </Can>
          </Form.Item>
        </Form>

        {batch !== null ? (
          <ReadableTable
            tableUi={false}
            rowKey="agentId"
            size="small"
            pagination={false}
            columns={targetColumns}
            reading={batch.targets}
            emptyText={
              <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('batch.targetsEmpty')} />
            }
            scroll={{ x: 620 }}
            title={() => (
              <Space size={8}>
                <Tag>{batch.status}</Tag>
                <Typography.Text type="secondary">
                  {batch.cancelRequested
                    ? t('batch.cancelRequestedYes')
                    : t('batch.cancelRequestedNo')}
                </Typography.Text>
                {batch.status === 'RUNNING' && !batch.cancelRequested ? (
                  <Can button="agents.dispatch">
                    <Popconfirm
                      title={t('batch.cancelConfirm')}
                      description={t('batch.cancelConfirmBody')}
                      okText={t('batch.cancel')}
                      cancelText={t('common.rethink')}
                      okButtonProps={{ danger: true }}
                      onConfirm={() => void onCancel()}
                    >
                      <Button size="small" danger icon={<StopOutlined />} loading={cancelling}>
                        {t('batch.cancel')}
                      </Button>
                    </Popconfirm>
                  </Can>
                ) : null}
              </Space>
            )}
          />
        ) : null}

        <ReadableTable
          tableUi={false}
          rowKey="id"
          size="small"
          pagination={false}
          columns={historyColumns}
          reading={history?.records ?? null}
          scroll={{ x: 560 }}
          title={() => (
            <Space size={8}>
              {t('batch.history')}
              <Button
                size="small"
                icon={<ReloadOutlined />}
                onClick={() =>
                  void reloadHistory(history?.current ?? 1, history?.size ?? DEFAULT_PAGE_SIZE)
                }
              >
                {t('common.refresh')}
              </Button>
            </Space>
          )}
          emptyText={
            <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('batch.historyEmpty')} />
          }
        />
        <PageBar
          page={history}
          marginTop={0}
          onChange={(current, size) => void reloadHistory(current, size)}
        />
      </Space>
    </Drawer>
  );
}
