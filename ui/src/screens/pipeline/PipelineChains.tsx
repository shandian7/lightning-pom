import { DeleteOutlined, EditOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import {
  Button,
  Card,
  Empty,
  Input,
  InputNumber,
  Modal,
  Pagination,
  Popconfirm,
  Select,
  Space,
  Switch,
  Tag,
  Typography,
} from 'antd';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  createPipelineChain,
  deletePipelineChain,
  isFailure,
  listPipelines,
  listPipelineChainEventsForChain,
  listPipelineChains,
  listPipelineGrants,
  updatePipelineChain,
  type Failure,
  type Page,
  type PipelineChainEventState,
  type PipelineChainEventView,
  type PipelineChainOnBusy,
  type PipelineChainOnStatus,
  type PipelineChainView,
  type PipelineChainWrite,
  type PipelineDefinitionSummaryView,
  type PipelineGrantView,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { IdentifierText } from '../../components/IdentifierText';
import { InlineFailures } from '../../components/InlineFailures';
import { ReadableTable } from '../../components/ReadableTable';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { Can, usePermissions } from '../../permissions/PermissionProvider';
import { formatDurationSeconds, when } from '../../utils/time';
import { chainEventStateKey, onBusyKey, runStatusKey, statusColor } from './i18n/labels';
import { useReadFailure } from '../../hooks/useReadFailure';

const STATUSES: PipelineChainOnStatus[] = [
  'SUCCEEDED',
  'FAILED',
  'PARTIAL',
  'ABNORMAL',
  'CANCELLED',
  'ANY',
];

export function PipelineChains(props: { definitionId: string; report: Reporter }) {
  const permissions = usePermissions();
  const onReadFailure = props.report('pipeline-chains-read');
  const onWriteFailure = props.report('pipeline-chains-write');
  const onReadFailureRef = useRef(onReadFailure);
  onReadFailureRef.current = onReadFailure;
  const [readFailures, setReadFailures] = useState<{
    chains?: Failure;
    definitions?: Failure;
    grants?: Failure;
  }>({});
  const [page, setPage] = useState<Page<PipelineChainView> | null>(null);
  const [definitions, setDefinitions] = useState<PipelineDefinitionSummaryView[]>([]);
  const [grants, setGrants] = useState<PipelineGrantView[]>([]);
  const [grantId, setGrantId] = useState<string | null>(null);
  const [current, setCurrent] = useState(1);
  const [size, setSize] = useState(10);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [editing, setEditing] = useState<PipelineChainView | 'new' | null>(null);
  const [downstreamDefinitionId, setDownstreamDefinitionId] = useState<string | undefined>();
  const [onStatus, setOnStatus] = useState<PipelineChainOnStatus>('SUCCEEDED');
  const [whenExpression, setWhenExpression] = useState('');
  const [onBusy, setOnBusy] = useState<PipelineChainOnBusy>('SKIP');
  const [queueTtlSeconds, setQueueTtlSeconds] = useState(3600);
  const [enabled, setEnabled] = useState(true);
  const [parameterMapping, setParameterMapping] = useState('{}');

  const mayReadGrants = permissions.can('MANAGE_PIPELINE_GRANTS');

  const reload = useCallback(async () => {
    setLoading(true);
    const [chainAnswer, definitionAnswer, grantAnswer] = await Promise.all([
      listPipelineChains(props.definitionId, current, size),
      listPipelines(1, 200),
      mayReadGrants ? listPipelineGrants('OUTBOUND', 1, 200) : Promise.resolve(null),
    ]);
    const failures: { chains?: Failure; definitions?: Failure; grants?: Failure } = {};
    if (isFailure(chainAnswer)) {
      failures.chains = chainAnswer;
    } else {
      setPage(chainAnswer);
    }
    if (isFailure(definitionAnswer)) {
      failures.definitions = definitionAnswer;
    } else {
      setDefinitions(definitionAnswer.records);
    }
    if (grantAnswer !== null) {
      if (isFailure(grantAnswer)) {
        failures.grants = grantAnswer;
      } else if (Array.isArray(grantAnswer.records)) {
        setGrants(
          grantAnswer.records.filter((grant) => grant.upstreamDefinitionId === props.definitionId),
        );
      }
    }
    setReadFailures(failures);
    onReadFailureRef.current(escalatedFailure(Object.values(failures)));
    setLoading(false);
  }, [props.definitionId, current, size, mayReadGrants]);

  useEffect(() => {
    void reload();
  }, [reload]);

  // The editor opener only drives setState, so it stays stable across renders.
  const open = useCallback((chain: PipelineChainView | 'new') => {
    setEditing(chain);
    setGrantId(chain === 'new' ? null : chain.grantId);
    setDownstreamDefinitionId(chain === 'new' ? undefined : chain.downstreamDefinitionId);
    setOnStatus(chain === 'new' ? 'SUCCEEDED' : chain.onStatus);
    setWhenExpression(chain === 'new' ? '' : (chain.whenExpression ?? ''));
    setOnBusy(chain === 'new' ? 'SKIP' : chain.onBusy);
    setQueueTtlSeconds(chain === 'new' ? 3600 : chain.queueTtlSeconds);
    setEnabled(chain === 'new' ? true : chain.enabled);
    setParameterMapping(chain === 'new' ? '{}' : JSON.stringify(chain.parameterMapping, null, 2));
  }, []);

  const save = async () => {
    if (!editing || !downstreamDefinitionId) return;
    let mapping: Record<string, string>;
    try {
      const parsed: unknown = JSON.parse(parameterMapping);
      if (
        typeof parsed !== 'object' ||
        parsed === null ||
        Array.isArray(parsed) ||
        Object.values(parsed).some((value) => typeof value !== 'string')
      ) {
        throw new Error('mapping');
      }
      mapping = parsed as Record<string, string>;
    } catch {
      onWriteFailure({
        kind: 'unknown',
        code: 'PIPELINE_CHAIN_INVALID',
        message: { text: t('pipelines.chains.mappingInvalid') },
      });
      return;
    }
    const body: PipelineChainWrite = {
      downstreamDefinitionId,
      downstreamDefinitionVersion: editing === 'new' ? null : editing.downstreamDefinitionVersion,
      parameterMapping: mapping,
      onStatus,
      whenExpression: whenExpression.trim(),
      onBusy,
      queueTtlSeconds,
      grantId,
      enabled,
    };
    setBusy(true);
    const answer =
      editing === 'new'
        ? await createPipelineChain(props.definitionId, body)
        : await updatePipelineChain(editing.id, body);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    setEditing(null);
    await reload();
  };

  const remove = useCallback(
    async (chain: PipelineChainView) => {
      setBusy(true);
      const answer = await deletePipelineChain(chain.id);
      setBusy(false);
      if (isFailure(answer)) return onWriteFailure(answer);
      onWriteFailure(null);
      await reload();
    },
    [onWriteFailure, reload],
  );

  const toggle = useCallback(
    async (chain: PipelineChainView) => {
      setBusy(true);
      const answer = await updatePipelineChain(chain.id, { enabled: !chain.enabled });
      setBusy(false);
      if (isFailure(answer)) return onWriteFailure(answer);
      onWriteFailure(null);
      await reload();
    },
    [onWriteFailure, reload],
  );

  // Both names are resolved per rendered cell; scanning the definition and grant lists there made the
  // table's cost grow with the tenant's catalogue. One Map per read keeps the cell lookups O(1).
  const definitionNames = useMemo(
    () => new Map(definitions.map((definition) => [definition.id, definition.name])),
    [definitions],
  );
  const grantsById = useMemo(() => new Map(grants.map((grant) => [grant.id, grant])), [grants]);

  const definitionName = useCallback(
    (id: string) => definitionNames.get(id) ?? id,
    [definitionNames],
  );

  const now = Date.now();
  const selectableGrants = grants.filter(
    (grant) =>
      grant.approved &&
      grant.enabled &&
      grant.scopes.includes('TRIGGER') &&
      (grant.expiresAtEpochMillis == null || grant.expiresAtEpochMillis > now),
  );

  const grantFor = useCallback(
    (chain: PipelineChainView) => (chain.grantId ? (grantsById.get(chain.grantId) ?? null) : null),
    [grantsById],
  );

  // The colour is derived from the same condition as the sentence, never from comparing the rendered
  // string - a translation change (or a new locale) must not silently recolour the state.
  const grantState = useCallback(
    (grant: PipelineGrantView): { color: string; label: string } => {
      if (!grant.enabled) return { color: 'red', label: t('pipelines.grants.revoked') };
      if (grant.expiresAtEpochMillis != null && grant.expiresAtEpochMillis <= Date.now()) {
        return { color: 'red', label: t('pipelines.grants.expired') };
      }
      return grant.approved
        ? { color: 'green', label: t('pipelines.grants.approved') }
        : { color: 'orange', label: t('pipelines.grants.pending') };
    },
    [t],
  );

  const columns = useMemo(
    () => [
      {
        title: t('pipelines.chains.downstream'),
        key: 'downstream',
        render: (_: unknown, chain: PipelineChainView) =>
          definitionName(chain.downstreamDefinitionId),
      },
      {
        title: t('pipelines.chains.counterparty'),
        key: 'counterparty',
        render: (_: unknown, chain: PipelineChainView) => {
          if (!chain.grantId) return <Tag>{t('pipelines.chains.sameTenant')}</Tag>;
          const grant = grantFor(chain);
          return (
            <Space wrap size={4}>
              <Tag color="blue">{t('pipelines.chains.crossTenant')}</Tag>
              <Typography.Text code>{grant?.counterpartyTenantId ?? chain.grantId}</Typography.Text>
            </Space>
          );
        },
      },
      {
        title: t('pipelines.chains.grantState'),
        key: 'grantState',
        render: (_: unknown, chain: PipelineChainView) => {
          const grant = grantFor(chain);
          if (!grant) return '—';
          const state = grantState(grant);
          return <Tag color={state.color}>{state.label}</Tag>;
        },
      },
      {
        title: t('pipelines.chains.onStatus'),
        dataIndex: 'onStatus',
        key: 'onStatus',
        render: (status: PipelineChainOnStatus) => (
          <Tag color={statusColor(status)}>{t(runStatusKey(status))}</Tag>
        ),
      },
      {
        title: t('pipelines.chains.onBusy'),
        dataIndex: 'onBusy',
        key: 'onBusy',
        render: (value: PipelineChainOnBusy) => t(onBusyKey(value)),
      },
      {
        title: t('pipelines.chains.ttl'),
        dataIndex: 'queueTtlSeconds',
        key: 'queueTtlSeconds',
        render: (value: number) => formatDurationSeconds(value),
      },
      {
        title: t('pipelines.enabled'),
        dataIndex: 'enabled',
        key: 'enabled',
        render: (_: unknown, chain: PipelineChainView) => (
          <Can action="MANAGE_PIPELINE_CHAINS">
            <Switch checked={chain.enabled} disabled={busy} onChange={() => void toggle(chain)} />
          </Can>
        ),
      },
      {
        title: t('common.actions'),
        key: 'actions',
        render: (_: unknown, chain: PipelineChainView) => (
          <Can action="MANAGE_PIPELINE_CHAINS">
            <Space>
              <Button
                icon={<EditOutlined />}
                aria-label={t('common.edit')}
                onClick={() => open(chain)}
              />
              <Popconfirm
                title={t('pipelines.deleteNamedConfirm', {
                  name: definitionName(chain.downstreamDefinitionId),
                })}
                onConfirm={() => void remove(chain)}
              >
                <Button danger icon={<DeleteOutlined />} aria-label={t('common.delete')} />
              </Popconfirm>
            </Space>
          </Can>
        ),
      },
    ],
    [
      t,
      definitionName,
      grantFor,
      grantState,
      statusColor,
      runStatusKey,
      onBusyKey,
      formatDurationSeconds,
      busy,
      toggle,
      open,
      remove,
    ],
  );

  return (
    <Card
      title={t('pipelines.chains.title')}
      extra={
        <Space>
          <Can action="MANAGE_PIPELINE_CHAINS">
            <Button
              type="primary"
              icon={<PlusOutlined />}
              aria-label={t('pipelines.chains.create')}
              onClick={() => open('new')}
            >
              {t('pipelines.chains.create')}
            </Button>
          </Can>
          <Button icon={<ReloadOutlined />} loading={loading} onClick={() => void reload()} />
        </Space>
      }
    >
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <Typography.Text type="secondary">{t('pipelines.chains.description')}</Typography.Text>
        <InlineFailures
          failures={[readFailures.chains, readFailures.definitions, readFailures.grants]}
          onRetry={() => void reload()}
        />
        <ReadableTable
          tableId="pipeline-chains"
          rowKey="id"
          loading={loading}
          reading={page?.records ?? null}
          unreadText={<Empty description={t('pipelines.chains.unread')} />}
          emptyText={<Empty description={t('pipelines.chains.empty')} />}
          columns={columns}
          pagination={false}
          toolbarExtra={
            <Pagination
              current={current}
              pageSize={size}
              total={page?.total ?? 0}
              showSizeChanger
              onChange={(nextCurrent, nextSize) => {
                setCurrent(nextCurrent);
                setSize(nextSize);
              }}
            />
          }
          expandable={{
            expandedRowRender: (chain) => (
              <ChainRecentEvents chainId={chain.id} report={props.report} />
            ),
          }}
        />
      </Space>
      <Modal
        title={editing === 'new' ? t('pipelines.chains.create') : t('pipelines.chains.edit')}
        open={editing != null}
        onOk={() => void save()}
        onCancel={() => setEditing(null)}
        confirmLoading={busy}
        okButtonProps={{ disabled: !downstreamDefinitionId }}
      >
        <Space orientation="vertical" size={12} style={{ width: '100%' }}>
          <label htmlFor="chain-grant">
            {t('pipelines.chains.grant')}
            <Select
              id="chain-grant"
              style={{ width: '100%' }}
              allowClear
              value={grantId ?? undefined}
              placeholder={t('pipelines.chains.sameTenant')}
              onChange={(value) => {
                const next = value ?? null;
                setGrantId(next);
                const grant = grants.find((item) => item.id === next);
                if (grant) setDownstreamDefinitionId(grant.downstreamDefinitionId);
              }}
              options={selectableGrants.map((grant) => ({
                value: grant.id,
                label: `${grant.counterpartyTenantId} · ${grant.downstreamDefinitionId}`,
              }))}
            />
          </label>
          {grantId ? (
            <Typography.Text type="secondary">
              {t('pipelines.chains.counterparty')}:{' '}
              {grants.find((grant) => grant.id === grantId)?.counterpartyTenantId ?? grantId}
            </Typography.Text>
          ) : null}
          <label htmlFor="chain-downstream">
            {t('pipelines.chains.downstream')}
            <Select
              id="chain-downstream"
              style={{ width: '100%' }}
              value={downstreamDefinitionId}
              disabled={grantId != null}
              onChange={setDownstreamDefinitionId}
              options={definitions.map((definition) => ({
                value: definition.id,
                label: definition.name,
                disabled: definition.id === props.definitionId,
              }))}
            />
          </label>
          <label htmlFor="chain-status">
            {t('pipelines.chains.onStatus')}
            <Select
              id="chain-status"
              style={{ width: '100%' }}
              value={onStatus}
              onChange={setOnStatus}
              options={STATUSES.map((status) => ({
                value: status,
                label: t(runStatusKey(status)),
              }))}
            />
          </label>
          <label htmlFor="chain-when">
            {t('pipelines.chains.when')}
            <Input.TextArea
              id="chain-when"
              value={whenExpression}
              onChange={(event) => setWhenExpression(event.target.value)}
              placeholder="outputs.deploy == 'success'"
              autoSize={{ minRows: 2, maxRows: 4 }}
            />
          </label>
          <label htmlFor="chain-mapping">
            {t('pipelines.chains.mapping')}
            <Input.TextArea
              id="chain-mapping"
              value={parameterMapping}
              onChange={(event) => setParameterMapping(event.target.value)}
              autoSize={{ minRows: 3, maxRows: 6 }}
            />
          </label>
          <Space wrap>
            <label htmlFor="chain-busy">
              {t('pipelines.chains.onBusy')}
              <Select
                id="chain-busy"
                value={onBusy}
                onChange={setOnBusy}
                options={[
                  { value: 'SKIP', label: t(onBusyKey('SKIP')) },
                  { value: 'QUEUE', label: t(onBusyKey('QUEUE')) },
                ]}
              />
            </label>
            <label htmlFor="chain-ttl">
              {t('pipelines.chains.ttl')}
              <InputNumber
                id="chain-ttl"
                min={1}
                max={86400}
                value={queueTtlSeconds}
                onChange={(value) => setQueueTtlSeconds(value ?? 3600)}
              />
            </label>
            <span>{t('pipelines.enabled')}</span>
            <Switch checked={enabled} onChange={setEnabled} />
          </Space>
        </Space>
      </Modal>
    </Card>
  );
}

function ChainRecentEvents(props: { chainId: string; report: Reporter }) {
  const onReadFailure = props.report('pipeline-chain-events');
  const onReadFailureRef = useRef(onReadFailure);
  onReadFailureRef.current = onReadFailure;
  const [readFailure, setReadFailure] = useReadFailure();
  const [readEpoch, setReadEpoch] = useState(0);
  const [page, setPage] = useState<Page<PipelineChainEventView> | null>(null);

  useEffect(() => {
    let live = true;
    void listPipelineChainEventsForChain(props.chainId, 1, 5).then((answer) => {
      if (!live) return;
      if (isFailure(answer)) {
        setReadFailure(answer);
        onReadFailureRef.current(escalatedFailure([answer]));
      } else if (Array.isArray(answer.records)) {
        setReadFailure(null);
        setPage(answer);
        onReadFailureRef.current(null);
      } else {
        setPage({ records: [], total: 0, current: 1, size: 5, pages: 0 });
      }
    });
    return () => {
      live = false;
    };
  }, [props.chainId, readEpoch, setReadFailure]);

  return (
    <>
      <InlineFailures failures={[readFailure]} onRetry={() => setReadEpoch((value) => value + 1)} />
      <ReadableTable
        tableUi={false}
        size="small"
        rowKey="id"
        loading={page === null}
        reading={page?.records ?? null}
        emptyText={<Empty description={t('pipelines.chains.events.empty')} />}
        pagination={false}
        columns={[
          {
            title: t('pipelines.chains.events.state'),
            dataIndex: 'state',
            key: 'state',
            render: (state: PipelineChainEventState) => (
              <Tag color={statusColor(state)}>{t(chainEventStateKey(state))}</Tag>
            ),
          },
          {
            title: t('pipelines.chains.events.reason'),
            dataIndex: 'reason',
            key: 'reason',
            render: (reason: string | null) => reason ?? '—',
          },
          {
            title: t('pipelines.chains.events.downstream'),
            dataIndex: 'downstreamRunId',
            key: 'downstreamRunId',
            // The link names the downstream pipeline when this tenant owns that definition; a grant-based
            // chain keeps the run id, which only the authorized projection may replace with a name.
            render: (runId: string | null, event: PipelineChainEventView) => {
              if (runId === null) return '—';
              return (
                <Typography.Link href={`#/pipelines/runs/${event.downstreamDefinitionId}/${runId}`}>
                  {event.downstreamPipelineName ?? <IdentifierText id={runId} />}
                </Typography.Link>
              );
            },
          },
          {
            title: t('pipelines.chains.events.attempts'),
            dataIndex: 'attempts',
            key: 'attempts',
          },
          {
            title: t('pipelines.chains.events.created'),
            dataIndex: 'createdAtEpochMillis',
            key: 'createdAtEpochMillis',
            render: (value: number) => when(value),
          },
        ]}
      />
    </>
  );
}
