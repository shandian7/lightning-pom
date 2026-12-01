import { PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import {
  Alert,
  Button,
  Card,
  Checkbox,
  Empty,
  Input,
  InputNumber,
  Modal,
  Pagination,
  Select,
  Space,
  Switch,
  Table,
  Tag,
  Typography,
} from 'antd';
import { useCallback, useRef, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  approvePipelineGrant,
  createPipelineGrant,
  isFailure,
  listPipelineGrants,
  revokePipelineGrant,
  type Failure,
  type Page,
  type PipelineGrantDirection,
  type PipelineGrantScope,
  type PipelineGrantView,
  type PipelineGrantWrite,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { t, type MessageKey } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';

const DIRECTIONS: PipelineGrantDirection[] = ['INBOUND', 'OUTBOUND'];
const SCOPES: PipelineGrantScope[] = [
  'TRIGGER',
  'CALL',
  'READ_STATUS',
  'READ_OUTPUT',
  'READ_ARTIFACT',
  'READ_LOG',
];

function grantStateKey(grant: PipelineGrantView): MessageKey {
  if (!grant.enabled) return 'pipelines.grants.revoked';
  if (grant.expiresAtEpochMillis != null && grant.expiresAtEpochMillis <= Date.now()) {
    return 'pipelines.grants.expired';
  }
  return grant.approved ? 'pipelines.grants.approved' : 'pipelines.grants.pending';
}

function timeText(epochMillis: number | null): string {
  return epochMillis == null ? '—' : new Date(epochMillis).toLocaleString();
}

/** The tenant-side mirror of §17.10.3: apply, approve the counterparty's mirror, or revoke. */
export function PipelineGrants(props: { report: Reporter; onBack: () => void }) {
  const onReadFailure = props.report('pipeline-grants-read');
  const onWriteFailure = props.report('pipeline-grants-write');
  const onReadFailureRef = useRef(onReadFailure);
  onReadFailureRef.current = onReadFailure;
  const [direction, setDirection] = useState<PipelineGrantDirection>('INBOUND');
  const [readFailure, setReadFailure] = useState<Failure | null>(null);
  const [page, setPage] = useState<Page<PipelineGrantView> | null>(null);
  const [current, setCurrent] = useState(1);
  const [size, setSize] = useState(DEFAULT_PAGE_SIZE);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState<string | null>(null);
  const [creating, setCreating] = useState(false);
  const [formDirection, setFormDirection] = useState<PipelineGrantDirection>('INBOUND');
  const [counterpartyTenantId, setCounterpartyTenantId] = useState('');
  const [upstreamDefinitionId, setUpstreamDefinitionId] = useState('');
  const [downstreamDefinitionId, setDownstreamDefinitionId] = useState('');
  const [scopes, setScopes] = useState<PipelineGrantScope[]>(['TRIGGER']);
  const [expiresInHours, setExpiresInHours] = useState<number | null>(null);
  const [enabled, setEnabled] = useState(true);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listPipelineGrants(direction, current, size);
    if (isFailure(answer)) {
      setReadFailure(answer);
      onReadFailureRef.current(escalatedFailure([answer]));
    } else {
      setReadFailure(null);
      setPage(answer);
      onReadFailureRef.current(null);
    }
    setLoading(false);
    return !isFailure(answer);
  }, [direction, current, size]);

  const { refresh } = useLiveRefresh(reload, {
    subject: `${direction}:${current}:${size}`,
  });

  const open = () => {
    setFormDirection(direction);
    setCounterpartyTenantId('');
    setUpstreamDefinitionId('');
    setDownstreamDefinitionId('');
    setScopes(['TRIGGER']);
    setExpiresInHours(null);
    setEnabled(true);
    setCreating(true);
  };

  const canSubmit =
    counterpartyTenantId.trim().length > 0 &&
    upstreamDefinitionId.trim().length > 0 &&
    downstreamDefinitionId.trim().length > 0 &&
    scopes.length > 0;

  const submit = async () => {
    if (!canSubmit) return;
    const body: PipelineGrantWrite = {
      direction: formDirection,
      counterpartyTenantId: counterpartyTenantId.trim(),
      upstreamDefinitionId: upstreamDefinitionId.trim(),
      downstreamDefinitionId: downstreamDefinitionId.trim(),
      scopes,
      enabled,
      expiresAtEpochMillis:
        expiresInHours == null ? null : Date.now() + expiresInHours * 60 * 60 * 1000,
    };
    setBusy('create');
    const answer = await createPipelineGrant(body);
    setBusy(null);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    setCreating(false);
    await reload();
  };

  const act = async (grant: PipelineGrantView, action: 'approve' | 'revoke') => {
    setBusy(grant.id);
    const answer =
      action === 'approve'
        ? await approvePipelineGrant(grant.id)
        : await revokePipelineGrant(grant.id);
    setBusy(null);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    await reload();
  };

  const columns = [
    {
      title: t('pipelines.grants.direction'),
      dataIndex: 'direction',
      key: 'direction',
      render: (value: PipelineGrantDirection) => <Tag>{value}</Tag>,
    },
    {
      title: t('pipelines.grants.counterparty'),
      dataIndex: 'counterpartyTenantId',
      key: 'counterpartyTenantId',
      render: (value: string) => <Typography.Text code>{value}</Typography.Text>,
    },
    {
      title: t('pipelines.grants.upstream'),
      dataIndex: 'upstreamDefinitionId',
      key: 'upstreamDefinitionId',
      render: (value: string) => <Typography.Text code>{value}</Typography.Text>,
    },
    {
      title: t('pipelines.grants.downstream'),
      dataIndex: 'downstreamDefinitionId',
      key: 'downstreamDefinitionId',
      render: (value: string) => <Typography.Text code>{value}</Typography.Text>,
    },
    {
      title: t('pipelines.grants.scopes'),
      dataIndex: 'scopes',
      key: 'scopes',
      render: (values: PipelineGrantScope[]) => (
        <Space wrap size={4}>
          {values.map((scope) => (
            <Tag key={scope}>{scope}</Tag>
          ))}
        </Space>
      ),
    },
    {
      title: t('common.status'),
      key: 'state',
      render: (_: unknown, grant: PipelineGrantView) => {
        const state = grantStateKey(grant);
        return (
          <Tag
            color={
              state === 'pipelines.grants.approved'
                ? 'green'
                : state === 'pipelines.grants.pending'
                  ? 'orange'
                  : 'red'
            }
          >
            {t(state)}
          </Tag>
        );
      },
    },
    {
      title: t('pipelines.grants.expires'),
      dataIndex: 'expiresAtEpochMillis',
      key: 'expiresAtEpochMillis',
      render: (value: number | null) => timeText(value),
    },
    {
      title: t('common.actions'),
      key: 'actions',
      render: (_: unknown, grant: PipelineGrantView) => (
        <Can action="MANAGE_PIPELINE_GRANTS">
          <Space>
            {grant.direction === 'INBOUND' && grant.enabled && !grant.approved ? (
              <Button loading={busy === grant.id} onClick={() => void act(grant, 'approve')}>
                {t('pipelines.grants.approve')}
              </Button>
            ) : null}
            {grant.enabled ? (
              <Button danger loading={busy === grant.id} onClick={() => void act(grant, 'revoke')}>
                {t('pipelines.grants.revoke')}
              </Button>
            ) : null}
          </Space>
        </Can>
      ),
    },
  ];

  return (
    <Card>
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <Space wrap>
          <Button onClick={props.onBack}>← {t('pipelines.title')}</Button>
          <Typography.Title level={3}>{t('pipelines.grants.title')}</Typography.Title>
          <Can action="MANAGE_PIPELINE_GRANTS">
            <Button type="primary" icon={<PlusOutlined />} onClick={open}>
              {t('pipelines.grants.create')}
            </Button>
          </Can>
          <Select
            aria-label={t('pipelines.grants.direction')}
            value={direction}
            style={{ width: 160 }}
            options={DIRECTIONS.map((value) => ({ value, label: value }))}
            onChange={(value) => {
              setDirection(value);
              setCurrent(1);
            }}
          />
          <Button icon={<ReloadOutlined />} loading={loading} onClick={() => void refresh()} />
        </Space>
        <Typography.Text type="secondary">{t('pipelines.grants.description')}</Typography.Text>
        <InlineFailures failures={[readFailure]} onRetry={() => void refresh()} />
        {page && page.records.length === 0 ? (
          <Empty description={t('pipelines.grants.empty')} />
        ) : null}
        <Table
          rowKey="id"
          loading={loading}
          dataSource={page?.records ?? []}
          columns={columns}
          pagination={false}
        />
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
        <Modal
          title={t('pipelines.grants.create')}
          open={creating}
          onOk={() => void submit()}
          onCancel={() => setCreating(false)}
          confirmLoading={busy === 'create'}
          okButtonProps={{ disabled: !canSubmit }}
        >
          <Space orientation="vertical" size={12} style={{ width: '100%' }}>
            <label htmlFor="grant-direction">
              {t('pipelines.grants.direction')}
              <Select
                id="grant-direction"
                style={{ width: '100%' }}
                value={formDirection}
                onChange={setFormDirection}
                options={DIRECTIONS.map((value) => ({ value, label: value }))}
              />
            </label>
            <label htmlFor="grant-counterparty">
              {t('pipelines.grants.counterparty')}
              <Input
                id="grant-counterparty"
                value={counterpartyTenantId}
                onChange={(event) => setCounterpartyTenantId(event.target.value)}
                placeholder="00000000-0000-0000-0000-000000000000"
              />
            </label>
            <label htmlFor="grant-upstream">
              {t('pipelines.grants.upstream')}
              <Input
                id="grant-upstream"
                value={upstreamDefinitionId}
                onChange={(event) => setUpstreamDefinitionId(event.target.value)}
              />
            </label>
            <label htmlFor="grant-downstream">
              {t('pipelines.grants.downstream')}
              <Input
                id="grant-downstream"
                value={downstreamDefinitionId}
                onChange={(event) => setDownstreamDefinitionId(event.target.value)}
              />
            </label>
            <Checkbox.Group
              value={scopes}
              onChange={(values) => setScopes(values as PipelineGrantScope[])}
              options={SCOPES.map((scope) => ({
                value: scope,
                label: t(`pipelines.grants.scope.${scope}`),
              }))}
            />
            <InputNumber
              min={1}
              max={8760}
              value={expiresInHours}
              onChange={(value) => setExpiresInHours(value)}
              placeholder={t('pipelines.grants.expiresInHours')}
              style={{ width: '100%' }}
              aria-label={t('pipelines.grants.expiresInHours')}
            />
            <Space>
              <span>{t('pipelines.enabled')}</span>
              <Switch checked={enabled} onChange={setEnabled} />
            </Space>
            <Alert type="info" title={t('pipelines.grants.hint')} />
          </Space>
        </Modal>
      </Space>
    </Card>
  );
}
