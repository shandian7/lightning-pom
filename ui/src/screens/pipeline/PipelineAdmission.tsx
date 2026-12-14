import { ArrowLeftOutlined, ReloadOutlined } from '@ant-design/icons';
import {
  Alert,
  Button,
  Card,
  Empty,
  Input,
  InputNumber,
  Modal,
  Pagination,
  Select,
  Space,
  Spin,
  Tag,
  Typography,
} from 'antd';
import { useCallback, useEffect, useMemo, useState, type ReactNode } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  admitPipelineQueueItem,
  expirePipelineQueueItem,
  isFailure,
  listPipelineConcurrencyPolicies,
  listPipelineQueue,
  listPlatformTenants,
  updatePipelineConcurrencyPolicy,
  type Page,
  type PipelineConcurrencyPolicyView,
  type PipelineQueueItemState,
  type PipelineQueueItemView,
  type PlatformTenantView,
} from '../../api/api';
import { EnumTag } from '../../components/EnumTag';
import { IdentifierText } from '../../components/IdentifierText';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { ReadableTable } from '../../components/ReadableTable';
import { escalatedFailure } from '../../components/failurePolicy';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { t } from '../../i18n/i18n';
import { usePermissions } from '../../permissions/PermissionProvider';
import { formatDuration } from '../../utils/time';
import { queueStateKey, statusColor } from './i18n/labels';
import { useReadFailure } from '../../hooks/useReadFailure';

const QUEUE_STATES: PipelineQueueItemState[] = [
  'WAITING',
  'CLAIMED',
  'ADMITTED',
  'EXPIRED',
  'CANCELLED',
];

/** The whole id, copyable and allowed to wrap: a shortened one cannot be pasted where it is needed. */
function idCell(id: string | null): ReactNode {
  if (id === null) {
    return '—';
  }
  return (
    <Typography.Text code copyable={{ text: id }} style={{ wordBreak: 'break-all' }}>
      {id}
    </Typography.Text>
  );
}

function QueueActionModal(props: {
  item: PipelineQueueItemView;
  action: 'admit' | 'expire';
  onClose: () => void;
  onDone: () => void;
  report: Reporter;
}) {
  const onWriteFailure = props.report('pipeline-admission-write');
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);
  const submit = async () => {
    setBusy(true);
    const answer =
      props.action === 'admit'
        ? await admitPipelineQueueItem(props.item.id, reason.trim())
        : await expirePipelineQueueItem(props.item.id, reason.trim());
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    props.onDone();
  };
  return (
    <Modal
      title={t(`pipelines.admission.${props.action}`)}
      open
      onOk={() => void submit()}
      onCancel={props.onClose}
      confirmLoading={busy}
      okButtonProps={{ disabled: reason.trim().length === 0 || reason.trim().length > 512 }}
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        <Typography.Text>
          {props.item.subjectType} · {idCell(props.item.subjectId)}
        </Typography.Text>
        <Input.TextArea
          value={reason}
          onChange={(event) => setReason(event.target.value)}
          maxLength={512}
          rows={3}
          aria-label={t('pipelines.admission.reason')}
          placeholder={t('pipelines.admission.reasonHint')}
        />
      </Space>
    </Modal>
  );
}

function PipelineQueueAdmin(props: { report: Reporter }) {
  const onReadFailure = props.report('pipeline-admission-read');
  const onWriteFailure = props.report('pipeline-admission-write');
  const [readFailure, setReadFailure] = useReadFailure();
  const [page, setPage] = useState<Page<PipelineQueueItemView> | null>(null);
  const [current, setCurrent] = useState(1);
  const [size, setSize] = useState(DEFAULT_PAGE_SIZE);
  const [tenantId, setTenantId] = useState('');
  const [platformTenants, setPlatformTenants] = useState<PlatformTenantView[]>([]);
  const [state, setState] = useState<PipelineQueueItemState | undefined>();
  const [action, setAction] = useState<{
    item: PipelineQueueItemView;
    action: 'admit' | 'expire';
  } | null>(null);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listPipelineQueue(tenantId.trim() || undefined, state, current, size);
    if (isFailure(answer)) {
      setReadFailure(answer);
      onReadFailure(escalatedFailure([answer]));
    } else {
      setReadFailure(null);
      setPage(answer);
      onReadFailure(null);
    }
    setLoading(false);
    return !isFailure(answer);
  }, [tenantId, state, current, size, onReadFailure, setReadFailure]);

  // The queue spans every tenant, so the filter offers the registry rather than asking for an id: this
  // directory is platform-only, which is what keeps a normal member from enumerating tenants.
  useEffect(() => {
    let alive = true;
    void listPlatformTenants().then((answer) => {
      if (alive && !isFailure(answer) && Array.isArray(answer)) setPlatformTenants(answer);
    });
    return () => {
      alive = false;
    };
  }, []);

  const [loading, setLoading] = useState(true);
  const { refresh } = useLiveRefresh(reload);
  // refresh's identity is stable, so the filters and page have to be named here: they change the request,
  // not the reader.
  useEffect(() => {
    void refresh();
  }, [refresh, tenantId, state, current, size]);

  const columns = useMemo(
    () => [
      {
        // The readable lead - what the entry is about. The queue spans every tenant, so a uuid first tells
        // the operator nothing they can act on.
        title: t('pipelines.admission.object'),
        key: 'object',
        render: (_: unknown, row: PipelineQueueItemView) => (
          <Space orientation="vertical" size={4}>
            <Typography.Text strong>{row.concurrencyKey}</Typography.Text>
            <Tag color={statusColor(row.state)}>{t(queueStateKey(row.state))}</Tag>
          </Space>
        ),
      },
      {
        title: t('pipelines.admission.id'),
        dataIndex: 'id',
        key: 'id',
        width: 130,
        render: (value: string) => <IdentifierText id={value} copyable />,
      },
      {
        title: t('pipelines.admission.tenant'),
        dataIndex: 'tenantId',
        key: 'tenantId',
        width: 160,
        render: (value: string, row: PipelineQueueItemView) => (
          <IdentifierText id={value} label={row.tenantName} copyable />
        ),
      },
      {
        title: t('pipelines.admission.subject'),
        key: 'subject',
        render: (_: unknown, row: PipelineQueueItemView) => (
          <Space orientation="vertical" size={0}>
            <span>{row.subjectType}</span>
            {idCell(row.subjectId)}
          </Space>
        ),
      },
      {
        title: t('pipelines.admission.run'),
        key: 'run',
        render: (_: unknown, row: PipelineQueueItemView) => idCell(row.runId),
      },
      {
        title: t('pipelines.admission.priority'),
        dataIndex: 'priority',
        key: 'priority',
      },
      {
        title: t('pipelines.admission.wait'),
        key: 'wait',
        render: (_: unknown, row: PipelineQueueItemView) => formatDuration(row.waitMillis),
      },
      {
        title: t('common.actions'),
        key: 'actions',
        render: (_: unknown, row: PipelineQueueItemView) =>
          row.state === 'WAITING' || row.state === 'CLAIMED' ? (
            <Space wrap>
              <Button type="primary" onClick={() => setAction({ item: row, action: 'admit' })}>
                {t('pipelines.admission.admit')}
              </Button>
              <Button danger onClick={() => setAction({ item: row, action: 'expire' })}>
                {t('pipelines.admission.expire')}
              </Button>
            </Space>
          ) : null,
      },
    ],
    [t, statusColor, queueStateKey, idCell, formatDuration, setAction],
  );

  return (
    <Card title={t('pipelines.admission.queueTitle')}>
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <Space wrap>
          <Select
            allowClear
            showSearch
            value={tenantId || undefined}
            options={platformTenants.map((tenant) => ({
              value: tenant.tenantId,
              label: tenant.displayName,
            }))}
            onChange={(value) => {
              setTenantId(value ?? '');
              setCurrent(1);
            }}
            filterOption={(input, option) =>
              String(option?.label ?? '')
                .toLowerCase()
                .includes(input.trim().toLowerCase())
            }
            placeholder={t('pipelines.admission.tenantFilter')}
            aria-label={t('pipelines.admission.tenantFilter')}
            style={{ width: 280 }}
          />
          <Select
            allowClear
            value={state}
            onChange={(value) => {
              setState(value);
              setCurrent(1);
            }}
            placeholder={t('pipelines.admission.stateFilter')}
            aria-label={t('pipelines.admission.stateFilter')}
            options={QUEUE_STATES.map((value) => ({
              value,
              label: t(queueStateKey(value)),
            }))}
            style={{ width: 180 }}
          />
          <Button icon={<ReloadOutlined />} loading={loading} onClick={() => void refresh()} />
        </Space>
        <InlineFailures failures={[readFailure]} onRetry={() => void refresh()} />
        <ReadableTable
          tableId="pipeline-admission-queue"
          rowKey="id"
          loading={loading}
          reading={page?.records ?? null}
          unreadText={<Empty description={t('pipelines.admission.unread')} />}
          emptyText={<Empty description={t('pipelines.admission.empty')} />}
          columns={columns}
          pagination={false}
          scroll={{ x: 1100 }}
          toolbarExtra={
            <Pagination
              current={current}
              pageSize={size}
              total={page?.total ?? 0}
              showSizeChanger
              onChange={(next, nextSize) => {
                setCurrent(next);
                setSize(nextSize);
              }}
            />
          }
        />
      </Space>
      {action ? (
        <QueueActionModal
          item={action.item}
          action={action.action}
          report={props.report}
          onClose={() => setAction(null)}
          onDone={() => {
            setAction(null);
            onWriteFailure(null);
            void refresh();
          }}
        />
      ) : null}
    </Card>
  );
}

function PolicyModal(props: {
  policy: PipelineConcurrencyPolicyView;
  onClose: () => void;
  onDone: () => void;
  report: Reporter;
}) {
  const onWriteFailure = props.report('pipeline-admission-write');
  const [maxActiveRuns, setMaxActiveRuns] = useState(props.policy.maxActiveRuns);
  const [maxActiveStages, setMaxActiveStages] = useState(props.policy.maxActiveStages);
  const [weight, setWeight] = useState(props.policy.weight);
  const [busy, setBusy] = useState(false);
  const submit = async () => {
    if (maxActiveRuns == null || maxActiveStages == null || weight == null) return;
    setBusy(true);
    const answer = await updatePipelineConcurrencyPolicy({
      scope: props.policy.scope,
      scopeKey: props.policy.scopeKey,
      tenantId: props.policy.tenantId,
      maxActiveRuns,
      maxActiveStages,
      weight,
      expectedVersion: props.policy.version,
    });
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    props.onDone();
  };
  return (
    <Modal
      title={`${t('pipelines.admission.edit')} · ${props.policy.scope}/${props.policy.scopeKey}`}
      open
      onOk={() => void submit()}
      onCancel={props.onClose}
      confirmLoading={busy}
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        <label htmlFor="policy-max-active-runs">{t('pipelines.admission.maxActiveRuns')}</label>
        <InputNumber
          id="policy-max-active-runs"
          min={1}
          value={maxActiveRuns}
          onChange={(value) => setMaxActiveRuns(value ?? 0)}
          aria-label={t('pipelines.admission.maxActiveRuns')}
          style={{ width: '100%' }}
        />
        <label htmlFor="policy-max-active-stages">{t('pipelines.admission.maxActiveStages')}</label>
        <InputNumber
          id="policy-max-active-stages"
          min={1}
          value={maxActiveStages}
          onChange={(value) => setMaxActiveStages(value ?? 0)}
          aria-label={t('pipelines.admission.maxActiveStages')}
          style={{ width: '100%' }}
        />
        <label htmlFor="policy-weight">{t('pipelines.admission.weight')}</label>
        <InputNumber
          id="policy-weight"
          min={1}
          max={100}
          value={weight}
          onChange={(value) => setWeight(value ?? 0)}
          aria-label={t('pipelines.admission.weight')}
          style={{ width: '100%' }}
        />
      </Space>
    </Modal>
  );
}

function PipelineLimitsAdmin(props: { report: Reporter }) {
  const onReadFailure = props.report('pipeline-admission-read');
  const [readFailure, setReadFailure] = useReadFailure();
  const [page, setPage] = useState<Page<PipelineConcurrencyPolicyView> | null>(null);
  const [current, setCurrent] = useState(1);
  const [size, setSize] = useState(DEFAULT_PAGE_SIZE);
  const [loading, setLoading] = useState(true);
  const [editing, setEditing] = useState<PipelineConcurrencyPolicyView | null>(null);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listPipelineConcurrencyPolicies(current, size);
    if (isFailure(answer)) {
      setReadFailure(answer);
      onReadFailure(escalatedFailure([answer]));
    } else {
      setReadFailure(null);
      setPage(answer);
      onReadFailure(null);
    }
    setLoading(false);
    return !isFailure(answer);
  }, [current, size, onReadFailure, setReadFailure]);

  const { refresh } = useLiveRefresh(reload);
  useEffect(() => {
    void refresh();
  }, [refresh, current, size]);

  const columns = useMemo(
    () => [
      {
        title: t('pipelines.admission.scope'),
        dataIndex: 'scope',
        key: 'scope',
        render: (scope: string) => <EnumTag domain="admissionScope" value={scope} />,
      },
      {
        title: t('pipelines.admission.scopeKey'),
        dataIndex: 'scopeKey',
        key: 'scopeKey',
        render: (value: string) => <Typography.Text code>{value}</Typography.Text>,
      },
      {
        // A policy may be global, so this tenant is often absent; when it is present the id stands alone as a
        // handle rather than being wrapped in a name this view does not carry.
        title: t('pipelines.admission.tenant'),
        dataIndex: 'tenantId',
        key: 'tenantId',
        width: 160,
        render: (value: string | null) => (
          <>{value === null ? '—' : <IdentifierText id={value} copyable />}</>
        ),
      },
      {
        title: t('pipelines.admission.maxActiveRuns'),
        dataIndex: 'maxActiveRuns',
        key: 'maxActiveRuns',
      },
      {
        title: t('pipelines.admission.maxActiveStages'),
        dataIndex: 'maxActiveStages',
        key: 'maxActiveStages',
      },
      {
        title: t('pipelines.admission.weight'),
        dataIndex: 'weight',
        key: 'weight',
      },
      {
        title: t('pipelines.admission.version'),
        dataIndex: 'version',
        key: 'version',
      },
      {
        title: t('common.actions'),
        key: 'actions',
        render: (_: unknown, row: PipelineConcurrencyPolicyView) => (
          <Button onClick={() => setEditing(row)}>{t('pipelines.admission.edit')}</Button>
        ),
      },
    ],
    [t, setEditing],
  );

  return (
    <Card title={t('pipelines.admission.limitsTitle')}>
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <Button icon={<ReloadOutlined />} loading={loading} onClick={() => void refresh()} />
        <InlineFailures failures={[readFailure]} onRetry={() => void refresh()} />
        <ReadableTable
          tableId="pipeline-admission-policies"
          rowKey={(row) => `${row.scope}:${row.tenantId}:${row.scopeKey}`}
          loading={loading}
          reading={page?.records ?? null}
          unreadText={<Empty description={t('pipelines.admission.unread')} />}
          emptyText={<Empty description={t('pipelines.admission.empty')} />}
          columns={columns}
          pagination={false}
          scroll={{ x: 900 }}
          toolbarExtra={
            <Pagination
              current={current}
              pageSize={size}
              total={page?.total ?? 0}
              showSizeChanger
              onChange={(next, nextSize) => {
                setCurrent(next);
                setSize(nextSize);
              }}
            />
          }
        />
      </Space>
      {editing ? (
        <PolicyModal
          policy={editing}
          report={props.report}
          onClose={() => setEditing(null)}
          onDone={() => {
            setEditing(null);
            void refresh();
          }}
        />
      ) : null}
    </Card>
  );
}

export function PipelineAdmission(props: { report: Reporter; onBack: () => void }) {
  const permissions = usePermissions();
  if (!permissions.loaded) return <Spin />;
  if (!permissions.can('MANAGE_PIPELINE_QUOTA')) {
    return (
      <Card>
        <Alert type="warning" title={t('pipelines.admission.platformOnly')} />
        <Button icon={<ArrowLeftOutlined aria-hidden="true" />} onClick={props.onBack}>
          {t('pipelines.admission.back')}
        </Button>
      </Card>
    );
  }
  return (
    <Space orientation="vertical" size={16} style={{ width: '100%' }}>
      <Space wrap>
        <h2 className="lp-detail-title">{t('pipelines.admission.title')}</h2>
        <Button icon={<ArrowLeftOutlined aria-hidden="true" />} onClick={props.onBack}>
          {t('pipelines.admission.back')}
        </Button>
      </Space>
      <PipelineQueueAdmin report={props.report} />
      <PipelineLimitsAdmin report={props.report} />
    </Space>
  );
}
