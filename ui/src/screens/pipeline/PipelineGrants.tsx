import { ArrowLeftOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons';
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
  Popconfirm,
  Select,
  Space,
  Switch,
  Tag,
  Typography,
} from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  approvePipelineGrant,
  createPipelineGrant,
  isFailure,
  listPipelineGrants,
  listPlatformTenants,
  listPipelines,
  revokePipelineGrant,
  type Failure,
  type Page,
  type PipelineDefinitionSummaryView,
  type PipelineGrantDirection,
  type PipelineGrantScope,
  type PipelineGrantView,
  type PipelineGrantWrite,
  type PlatformTenantView,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { IdentifierText } from '../../components/IdentifierText';
import { InlineFailures } from '../../components/InlineFailures';
import { ReadableTable } from '../../components/ReadableTable';
import { escalatedFailure } from '../../components/failurePolicy';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { t, type MessageKey } from '../../i18n/i18n';
import { Can, usePermissions } from '../../permissions/PermissionProvider';
import { when } from '../../utils/time';
import { grantDirectionKey, grantScopeKey } from './i18n/labels';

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
  return when(epochMillis);
}

/** The tenant-side mirror of §17.10.3: apply, approve the counterparty's mirror, or revoke. */
export function PipelineGrants(props: { report: Reporter; onBack: () => void }) {
  const permissions = usePermissions();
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
  const createWrite = useLocalWriteFailure(props.report, 'pipeline-grants-create');
  const createDirty =
    creating &&
    (counterpartyTenantId.trim().length > 0 ||
      upstreamDefinitionId.trim().length > 0 ||
      downstreamDefinitionId.trim().length > 0 ||
      expiresInHours !== null ||
      formDirection !== direction ||
      !enabled ||
      scopes.length !== 1 ||
      scopes[0] !== 'TRIGGER');
  const closeCreate = useCallback(() => {
    createWrite.clear();
    setCreating(false);
  }, [createWrite.clear]);
  const requestCloseCreate = useDirtyClose(createDirty, closeCreate);
  // The side of the grant that lives in this tenant is picked from its own catalogue; the counterparty's
  // side cannot be listed and stays an input.
  const [definitions, setDefinitions] = useState<PipelineDefinitionSummaryView[]>([]);
  // The counterparty itself is only discoverable by a platform administrator; everyone else asks the
  // other tenant for its id, so the field degrades to an input rather than offering a directory they
  // would be refused.
  const [platformTenants, setPlatformTenants] = useState<PlatformTenantView[]>([]);
  const mayPickCounterparty = permissions.permissions?.platformAdmin === true;

  useEffect(() => {
    let alive = true;
    void listPipelines(1, 200).then((answer) => {
      if (alive && !isFailure(answer) && Array.isArray(answer.records)) {
        setDefinitions(answer.records);
      }
    });
    if (mayPickCounterparty) {
      void listPlatformTenants().then((answer) => {
        if (alive && !isFailure(answer)) {
          setPlatformTenants(answer);
        }
      });
    }
    return () => {
      alive = false;
    };
  }, [mayPickCounterparty]);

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
    createWrite.clear();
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
    if (isFailure(answer)) {
      createWrite.note(answer);
      return;
    }
    createWrite.note(null);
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
      render: (value: PipelineGrantDirection) => <Tag>{t(grantDirectionKey(value))}</Tag>,
    },
    {
      // The name rides beside the id and is only ever read for a pair this grant already names; when the
      // other side has not approved yet (or the definition is gone) the short id is what remains.
      title: t('pipelines.grants.counterparty'),
      dataIndex: 'counterpartyTenantId',
      key: 'counterpartyTenantId',
      width: 180,
      render: (value: string, grant: PipelineGrantView) => (
        <IdentifierText id={value} label={grant.counterpartyTenantName} />
      ),
    },
    {
      title: t('pipelines.grants.upstream'),
      dataIndex: 'upstreamDefinitionId',
      key: 'upstreamDefinitionId',
      width: 220,
      render: (value: string, grant: PipelineGrantView) => (
        <IdentifierText id={value} label={grant.upstreamDefinitionName} />
      ),
    },
    {
      title: t('pipelines.grants.downstream'),
      dataIndex: 'downstreamDefinitionId',
      key: 'downstreamDefinitionId',
      width: 220,
      render: (value: string, grant: PipelineGrantView) => (
        <IdentifierText id={value} label={grant.downstreamDefinitionName} />
      ),
    },
    {
      title: t('pipelines.grants.scopes'),
      dataIndex: 'scopes',
      key: 'scopes',
      render: (values: PipelineGrantScope[]) => (
        <Space wrap size={4}>
          {values.map((scope) => (
            <Tag key={scope}>{t(grantScopeKey(scope))}</Tag>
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
              <Popconfirm
                title={t('pipelines.grant.revokeConfirm')}
                description={t('pipelines.grant.revokeBody')}
                okText={t('pipelines.grants.revoke')}
                cancelText={t('common.rethink')}
                okButtonProps={{ danger: true }}
                onConfirm={() => void act(grant, 'revoke')}
              >
                <Button danger loading={busy === grant.id}>
                  {t('pipelines.grants.revoke')}
                </Button>
              </Popconfirm>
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
          <Button icon={<ArrowLeftOutlined aria-hidden="true" />} onClick={props.onBack}>
            {t('pipelines.title')}
          </Button>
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
            options={DIRECTIONS.map((value) => ({
              value,
              label: t(grantDirectionKey(value)),
            }))}
            onChange={(value) => {
              setDirection(value);
              setCurrent(1);
            }}
          />
          <Button icon={<ReloadOutlined />} loading={loading} onClick={() => void refresh()} />
        </Space>
        <Typography.Text type="secondary">{t('pipelines.grants.description')}</Typography.Text>
        <InlineFailures failures={[readFailure]} onRetry={() => void refresh()} />
        <ReadableTable
          tableId="pipeline-grants"
          rowKey="id"
          loading={loading}
          reading={page?.records ?? null}
          unreadText={<Empty description={t('pipelines.grants.unread')} />}
          emptyText={<Empty description={t('pipelines.grants.empty')} />}
          columns={columns}
          pagination={false}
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
        <Modal
          title={t('pipelines.grants.create')}
          open={creating}
          onOk={() => void submit()}
          onCancel={requestCloseCreate}
          confirmLoading={busy === 'create'}
          okButtonProps={{ disabled: !canSubmit }}
        >
          <Space orientation="vertical" size={12} style={{ width: '100%' }}>
            <LocalWriteFailure failure={createWrite.failure} onClose={createWrite.clear} />
            <label htmlFor="grant-direction">
              {t('pipelines.grants.direction')}
              <Select
                id="grant-direction"
                style={{ width: '100%' }}
                value={formDirection}
                onChange={setFormDirection}
                options={DIRECTIONS.map((value) => ({
                  value,
                  label: t(grantDirectionKey(value)),
                }))}
              />
            </label>
            <label htmlFor="grant-counterparty">
              {t('pipelines.grants.counterparty')}
              {mayPickCounterparty ? (
                <Select
                  id="grant-counterparty"
                  style={{ width: '100%' }}
                  showSearch
                  popupMatchSelectWidth={false}
                  value={counterpartyTenantId || undefined}
                  options={platformTenants.map((tenant) => ({
                    value: tenant.tenantId,
                    label: `${tenant.displayName} (${tenant.tenantId})`,
                  }))}
                  onChange={(value) => setCounterpartyTenantId(value)}
                />
              ) : (
                // A normal owner has no directory to pick from - tenant isolation is exactly what stops it -
                // so this stays a typed id until the invite flow replaces it. The platform branch is a picker.
                // ux-allow UX003: cross-tenant blind input required by tenant isolation for Role.OWNER
                <Input
                  id="grant-counterparty"
                  value={counterpartyTenantId}
                  onChange={(event) => setCounterpartyTenantId(event.target.value)}
                  placeholder="00000000-0000-0000-0000-000000000000"
                />
              )}
            </label>
            {mayPickCounterparty ? null : (
              <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
                {t('pipelines.grants.counterpartyHint')}
              </Typography.Text>
            )}
            <GrantDefinitionField
              id="grant-upstream"
              local={formDirection === 'OUTBOUND'}
              value={upstreamDefinitionId}
              definitions={definitions}
              onChange={(value) => setUpstreamDefinitionId(value)}
            />
            <GrantDefinitionField
              id="grant-downstream"
              local={formDirection === 'INBOUND'}
              value={downstreamDefinitionId}
              definitions={definitions}
              onChange={(value) => setDownstreamDefinitionId(value)}
            />
            <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
              {t('pipelines.grants.remoteHint')}
            </Typography.Text>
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

/** One side of the grant. Whichever side belongs to this tenant is chosen from its pipeline catalogue by
 *  name; the counterparty's side has no readable directory and stays an id input, labelled as such. */
function GrantDefinitionField(props: {
  id: string;
  local: boolean;
  value: string;
  definitions: PipelineDefinitionSummaryView[];
  onChange: (value: string) => void;
}) {
  return (
    <label htmlFor={props.id}>
      {props.local ? t('pipelines.grants.localSide') : t('pipelines.grants.remoteSide')}
      {props.local ? (
        <Select
          id={props.id}
          style={{ width: '100%' }}
          showSearch
          popupMatchSelectWidth={false}
          value={props.value || undefined}
          placeholder={t('pipelines.grants.upstream')}
          options={props.definitions.map((pipeline) => ({
            value: pipeline.id,
            label: `${pipeline.name} · v${pipeline.definitionVersion}`,
          }))}
          onChange={(value) => props.onChange(value)}
        />
      ) : (
        <Input
          id={props.id}
          value={props.value}
          onChange={(event) => props.onChange(event.target.value.trim())}
        />
      )}
    </label>
  );
}
