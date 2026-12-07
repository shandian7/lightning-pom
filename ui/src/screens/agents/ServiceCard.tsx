import { ReloadOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Empty, Input, Modal, Popconfirm, Space, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  clearServiceLogs,
  createService,
  deleteService,
  isFailure,
  listServices,
  readServiceLogs,
  restartService,
  startService,
  stopService,
  updateService,
  type Agent,
  type Failure,
  type Page,
  type ServiceActualState,
  type ServiceHealth,
  type ServiceLogView,
  type ServiceRunMode,
  type ConstantServiceView,
  type ServiceWrite,
} from '../../api/api';
import { Can } from '../../permissions/PermissionProvider';
import { t } from '../../i18n/i18n';
import { InlineFailures } from '../../components/InlineFailures';
import { ReadableTable } from '../../components/ReadableTable';
import { escalatedFailure } from '../../components/failurePolicy';
import { useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { ServiceFormDrawer, type ServiceFormValues } from './ServiceFormDrawer';

/** The machine panel's constant-service card (M14-6). Read is READ_AGENTS; every write is MANAGE_SERVICES. */
export function ServiceCard(props: {
  agent: Agent;
  report: import('../../components/FailureAlert').Reporter;
}) {
  // The reporter is a fresh closure each render; the ref keeps the load effect from looping on it.
  const readReporter = useRef(props.report('agent-services'));
  readReporter.current = props.report('agent-services');
  // Immediate lifecycle/delete writes use the shell slot; the edit drawer owns its own refusal so its
  // fields stay visible beside the error.
  const onWriteFailure = props.report('agent-services-write');
  const editWrite = useLocalWriteFailure(props.report, 'agent-service-edit');
  const [page, setPage] = useState<Page<ConstantServiceView> | null>(null);
  const [readFailures, setReadFailures] = useState<{ list?: Failure; logs?: Failure }>({});
  const readFailuresRef = useRef<{ list?: Failure; logs?: Failure }>({});
  const noteReadFailure = useCallback((key: 'list' | 'logs', failure: Failure | null) => {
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
  const [loading, setLoading] = useState(true);
  const [busyId, setBusyId] = useState<string | null>(null);
  const [editing, setEditing] = useState<ConstantServiceView | 'new' | null>(null);
  const [deleting, setDeleting] = useState<ConstantServiceView | null>(null);
  const [confirmName, setConfirmName] = useState('');
  const [logs, setLogs] = useState<{ service: ConstantServiceView; view: ServiceLogView } | null>(
    null,
  );
  const [logsLoading, setLogsLoading] = useState(false);
  // The row whose log read failed, so the inline retry re-opens that same service.
  const logsTarget = useRef<ConstantServiceView | null>(null);
  const [clearing, setClearing] = useState<ConstantServiceView | null>(null);
  const [clearConfirm, setClearConfirm] = useState('');

  const load = useCallback(async () => {
    setLoading(true);
    const answer = await listServices(1, 200);
    setLoading(false);
    if (isFailure(answer)) {
      noteReadFailure('list', answer);
      return;
    }
    noteReadFailure('list', null);
    setPage(answer);
  }, [noteReadFailure]);

  useEffect(() => {
    void load();
  }, [load]);

  const services = (page?.records ?? []).filter((service) => service.agentId === props.agent.id);

  const run = useCallback(
    async (
      service: ConstantServiceView,
      action: () => Promise<true | import('../../api/api').Failure>,
    ) => {
      setBusyId(service.id);
      const answer = await action();
      setBusyId(null);
      if (typeof answer !== 'boolean') {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      await load();
    },
    [onWriteFailure, load],
  );

  const save = async (values: ServiceFormValues) => {
    // The drawer cannot submit without a target: it opens either on 'new' or on a row.
    if (editing === null) {
      return false;
    }
    const body: ServiceWrite = {
      agentId: props.agent.id,
      name: values.name,
      runMode: values.runMode,
      workingDirectory: values.workingDirectory,
      restartPolicy: values.restartPolicy,
      autoStart: values.autoStart,
      logMaxBytes: values.logMaxBytes,
      logKeepFiles: values.logKeepFiles,
      probeKind: values.probeKind,
      ...(values.probeKind !== 'NONE' ? { probePort: values.probePort } : {}),
      ...(values.probeKind === 'HTTP' ? { probePath: values.probePath } : {}),
      probeIntervalSeconds: values.probeIntervalSeconds,
      probeFailureThreshold: values.probeFailureThreshold,
      ...(values.runMode === 'JAR'
        ? { mainClass: values.mainClass, jvmArgs: values.jvmArgs, args: values.args }
        : {}),
      ...(values.runMode === 'FILE' ? { command: values.command } : {}),
      ...(values.runMode === 'SCRIPT'
        ? { scriptId: values.scriptId, command: values.command }
        : {}),
    };
    const answer =
      editing === 'new' ? await createService(body) : await updateService(editing.id, body);
    if (isFailure(answer)) {
      editWrite.note(answer);
      return false;
    }
    editWrite.note(null);
    setEditing(null);
    await load();
    return true;
  };

  const openLogs = useCallback(
    async (service: ConstantServiceView) => {
      logsTarget.current = service;
      setLogsLoading(true);
      const answer = await readServiceLogs(service.id, 200);
      setLogsLoading(false);
      if (isFailure(answer)) {
        noteReadFailure('logs', answer);
        return;
      }
      noteReadFailure('logs', null);
      setLogs({ service, view: answer });
    },
    [noteReadFailure],
  );

  const columns: TableProps<ConstantServiceView>['columns'] = useMemo(
    () => [
      { title: t('services.name'), dataIndex: 'name', key: 'name' },
      {
        title: t('services.mode'),
        dataIndex: 'runMode',
        key: 'runMode',
        render: (mode: ServiceRunMode) => <Tag>{mode}</Tag>,
      },
      {
        title: t('services.state'),
        key: 'state',
        render: (_, service) => <StateTags service={service} />,
      },
      {
        title: t('services.restartCount'),
        key: 'restarts',
        render: (_, service) => service.runtime?.restartCount ?? 0,
      },
      {
        title: t('services.version'),
        dataIndex: 'version',
        key: 'version',
      },
      {
        title: t('common.actions'),
        key: 'actions',
        render: (_, service) => (
          <Space size={4} wrap>
            <Can action="MANAGE_SERVICES">
              <Button
                size="small"
                loading={busyId === service.id}
                onClick={() => void run(service, () => startService(service.id))}
              >
                {t('services.start')}
              </Button>
              <Popconfirm
                title={t('services.stop')}
                okText={t('services.stop')}
                cancelText={t('common.cancel')}
                okButtonProps={{ danger: true }}
                onConfirm={() => void run(service, () => stopService(service.id))}
              >
                <Button size="small" loading={busyId === service.id}>
                  {t('services.stop')}
                </Button>
              </Popconfirm>
              <Popconfirm
                title={t('services.restart')}
                okText={t('services.restart')}
                cancelText={t('common.cancel')}
                okButtonProps={{ danger: true }}
                onConfirm={() => void run(service, () => restartService(service.id))}
              >
                <Button size="small" loading={busyId === service.id}>
                  {t('services.restart')}
                </Button>
              </Popconfirm>
              <Button
                size="small"
                disabled={service.hasEnvironment}
                title={service.hasEnvironment ? t('services.envEditBlocked') : undefined}
                onClick={() => setEditing(service)}
              >
                {t('common.edit')}
              </Button>
              <Button size="small" danger onClick={() => setDeleting(service)}>
                {t('common.delete')}
              </Button>
            </Can>
            <Button size="small" loading={logsLoading} onClick={() => void openLogs(service)}>
              {t('services.logs')}
            </Button>
          </Space>
        ),
      },
    ],
    [t, StateTags, busyId, run, setEditing, setDeleting, logsLoading, openLogs],
  );

  return (
    <Card
      title={t('services.title')}
      extra={
        <Space size={8}>
          <Button
            size="small"
            icon={<ReloadOutlined />}
            loading={loading}
            onClick={() => void load()}
          >
            {t('common.refresh')}
          </Button>
          <Can action="MANAGE_SERVICES">
            <Button size="small" type="primary" onClick={() => setEditing('new')}>
              {t('services.new')}
            </Button>
          </Can>
        </Space>
      }
    >
      <InlineFailures
        failures={[readFailures.list, readFailures.logs]}
        onRetry={() => {
          void load();
          const service = logsTarget.current;
          if (service !== null && readFailures.logs !== undefined) {
            void openLogs(service);
          }
        }}
      />
      <ReadableTable
        tableId="agent-services"
        rowKey="id"
        size="small"
        pagination={false}
        columns={columns}
        reading={services}
        emptyText={<Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('services.empty')} />}
        scroll={{ x: 620 }}
      />
      <ServiceFormDrawer
        open={editing !== null}
        service={editing === 'new' ? null : editing}
        writeFailure={editWrite.failure}
        onClearFailure={editWrite.clear}
        onClose={() => {
          editWrite.clear();
          setEditing(null);
        }}
        onSave={save}
      />
      <DeleteServiceModal
        service={deleting}
        confirmName={confirmName}
        onName={setConfirmName}
        onClose={() => {
          setDeleting(null);
          setConfirmName('');
        }}
        onDelete={async () => {
          if (deleting === null) {
            return;
          }
          setBusyId(deleting.id);
          const answer = await deleteService(deleting.id, confirmName);
          setBusyId(null);
          if (typeof answer !== 'boolean') {
            onWriteFailure(answer);
            return;
          }
          setDeleting(null);
          setConfirmName('');
          await load();
        }}
      />
      <ClearLogsModal
        service={clearing}
        confirmName={clearConfirm}
        onName={setClearConfirm}
        onClose={() => {
          setClearing(null);
          setClearConfirm('');
        }}
        onClear={async () => {
          if (clearing === null) {
            return;
          }
          const answer = await clearServiceLogs(clearing.id, clearConfirm);
          if (typeof answer !== 'boolean') {
            onWriteFailure(answer);
            return;
          }
          setClearing(null);
          setClearConfirm('');
        }}
      />
      <Modal
        open={logs !== null}
        title={
          logs === null ? t('services.logs') : t('services.logsOf', { name: logs.service.name })
        }
        width={760}
        onCancel={() => setLogs(null)}
        footer={
          logs === null ? null : (
            <Space>
              <Button onClick={() => void openLogs(logs.service)} loading={logsLoading}>
                {t('common.refresh')}
              </Button>
              <Can action="MANAGE_SERVICES">
                <Button
                  danger
                  onClick={() => {
                    setClearing(logs.service);
                    setClearConfirm('');
                    setLogs(null);
                  }}
                >
                  {t('services.clearLogs')}
                </Button>
              </Can>
            </Space>
          )
        }
      >
        {logs?.view.truncated ? (
          <Alert type="warning" showIcon title={t('services.logsTruncated')} />
        ) : null}
        <pre style={{ maxHeight: 420, overflow: 'auto', whiteSpace: 'pre-wrap' }}>
          {logs?.view.text || t('services.logsEmpty')}
        </pre>
        <Typography.Text type="secondary">
          {t('services.logsLines', { count: logs?.view.lines ?? 0 })}
        </Typography.Text>
      </Modal>
    </Card>
  );
}

function StateTags(props: { service: ConstantServiceView }) {
  const runtime = props.service.runtime;
  if (runtime === null) {
    return <Tag>{t('services.neverReported')}</Tag>;
  }
  const color = stateColor(runtime.actualState);
  const health = runtime.health ?? 'UNKNOWN';
  return (
    <Space size={4} wrap>
      <Tag color={color}>{runtime.actualState}</Tag>
      {health !== 'UNKNOWN' ? <Tag color={healthColor(health)}>{health}</Tag> : null}
      <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
        {runtime.desiredState}
      </Typography.Text>
      {runtime.pid !== null ? (
        <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
          pid {runtime.pid}
        </Typography.Text>
      ) : null}
      {runtime.lastError !== null ? (
        <Typography.Text type="danger" style={{ fontSize: 'var(--lp-font-xs)' }}>
          {runtime.lastError}
        </Typography.Text>
      ) : null}
      {runtime.probeError !== null ? (
        <Typography.Text type="danger" style={{ fontSize: 'var(--lp-font-xs)' }}>
          {runtime.probeError}
        </Typography.Text>
      ) : null}
    </Space>
  );
}

function stateColor(state: ServiceActualState): string | undefined {
  switch (state) {
    case 'RUNNING':
      return 'green';
    case 'FAILED':
      return 'red';
    case 'STARTING':
    case 'STOPPING':
      return 'blue';
    default:
      return undefined;
  }
}

function healthColor(health: ServiceHealth): string | undefined {
  switch (health) {
    case 'HEALTHY':
      return 'green';
    case 'UNHEALTHY':
      return 'red';
    default:
      return undefined;
  }
}

function ClearLogsModal(props: {
  service: ConstantServiceView | null;
  confirmName: string;
  onName: (value: string) => void;
  onClose: () => void;
  onClear: () => Promise<void>;
}) {
  return (
    <Modal
      open={props.service !== null}
      title={t('services.clearLogs')}
      onCancel={props.onClose}
      onOk={() => void props.onClear()}
      okButtonProps={{ danger: true, disabled: props.confirmName !== props.service?.name }}
      okText={t('services.clearLogs')}
    >
      <Typography.Paragraph>
        {t('services.clearLogsConfirm', { name: props.service?.name ?? '' })}
      </Typography.Paragraph>
      <Input
        value={props.confirmName}
        onChange={(event) => props.onName(event.target.value)}
        placeholder={t('services.confirmName')}
      />
      <Button size="small" type="link" onClick={() => props.onName(props.service?.name ?? '')}>
        {t('services.fillName')}
      </Button>
    </Modal>
  );
}

function DeleteServiceModal(props: {
  service: ConstantServiceView | null;
  confirmName: string;
  onName: (value: string) => void;
  onClose: () => void;
  onDelete: () => Promise<void>;
}) {
  return (
    <Modal
      open={props.service !== null}
      title={t('services.deleteTitle')}
      onCancel={props.onClose}
      onOk={() => void props.onDelete()}
      okButtonProps={{ danger: true, disabled: props.confirmName !== props.service?.name }}
      okText={t('common.delete')}
    >
      <Typography.Paragraph>
        {t('services.deleteConfirm', { name: props.service?.name ?? '' })}
      </Typography.Paragraph>
      <Input
        value={props.confirmName}
        onChange={(event) => props.onName(event.target.value)}
        placeholder={t('services.confirmName')}
      />
      <Button size="small" type="link" onClick={() => props.onName(props.service?.name ?? '')}>
        {t('services.fillName')}
      </Button>
    </Modal>
  );
}
