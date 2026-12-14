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
  Radio,
  Select,
  Space,
  Switch,
  Tag,
  Typography,
} from 'antd';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  approvePipelineGrant,
  createPipelineGrant,
  isFailure,
  listPipelineGrants,
  listPlatformTenants,
  listPipelines,
  revokePipelineGrant,
  type Page,
  type PipelineDefinitionSummaryView,
  type PipelineGrantDirection,
  type PipelineGrantScope,
  type PipelineGrantView,
  type PipelineGrantWrite,
  type PlatformTenantView,
} from '../../api/api';
import {
  createCrossTenantInvite,
  previewCrossTenantInvite,
  redeemCrossTenantInvite,
  type CrossTenantOfferedSide,
  type InviteCreatedView,
  type InvitePreviewView,
} from '../../api/crossTenantInvites';
import type { Reporter } from '../../components/FailureAlert';
import { IdentifierText } from '../../components/IdentifierText';
import { IssuedInvitesCard } from './IssuedInvitesCard';
import { InlineFailures } from '../../components/InlineFailures';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { EntitySelect, type EntityFetcher } from '../../components/selectors/EntitySelect';
import { ReadableTable } from '../../components/ReadableTable';
import { escalatedFailure } from '../../components/failurePolicy';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { t, type MessageKey } from '../../i18n/i18n';
import { Can, usePermissions } from '../../permissions/PermissionProvider';
import { when } from '../../utils/time';
import { asInviteFailure, InviteCodeReveal } from './PipelineTemplateShares';
import { grantDirectionKey, grantScopeKey } from './i18n/labels';
import { useReadFailure } from '../../hooks/useReadFailure';

const DIRECTIONS: PipelineGrantDirection[] = ['INBOUND', 'OUTBOUND'];
const SCOPES: PipelineGrantScope[] = [
  'TRIGGER',
  'CALL',
  'READ_STATUS',
  'READ_OUTPUT',
  'READ_ARTIFACT',
  'READ_LOG',
];
const OFFERED_SIDES: CrossTenantOfferedSide[] = ['UPSTREAM', 'DOWNSTREAM'];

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

/** This tenant's own pipeline catalogue, searched by name: the issuer picks one side, never types an id. */
const definitionFetcher: EntityFetcher = async (query, current, size) => {
  const answer = await listPipelines(current, size, query.trim() === '' ? undefined : query.trim());
  if (isFailure(answer)) return answer;
  return {
    ...answer,
    records: answer.records.map((pipeline) => ({
      value: pipeline.id,
      label: `${pipeline.name} · v${pipeline.definitionVersion}`,
    })),
  };
};

function offeredSideKey(side: CrossTenantOfferedSide): MessageKey {
  return side === 'UPSTREAM'
    ? 'pipelines.grants.invite.side.UPSTREAM'
    : 'pipelines.grants.invite.side.DOWNSTREAM';
}

/** Mint a grant invite: this tenant's own definition plus the role it plays in the pair. The counterparty
 *  receives the code and supplies their own matching side. */
export function CreateGrantInviteModal(props: {
  onClose: () => void;
  onDone: () => void;
  report: Reporter;
}) {
  const write = useLocalWriteFailure(props.report, 'pipeline-grants-invite');
  const [definitionId, setDefinitionId] = useState('');
  const [offeredSide, setOfferedSide] = useState<CrossTenantOfferedSide>('UPSTREAM');
  const [maxUses, setMaxUses] = useState(1);
  const [expiresInHours, setExpiresInHours] = useState<number | null>(null);
  const [created, setCreated] = useState<InviteCreatedView | null>(null);
  const [busy, setBusy] = useState(false);

  const generate = async () => {
    setBusy(true);
    const answer = await createCrossTenantInvite({
      inviteType: 'GRANT',
      resourceId: definitionId,
      offeredSide,
      maxUses,
      expiresAtEpochMillis:
        expiresInHours == null ? undefined : Date.now() + expiresInHours * 60 * 60 * 1000,
    });
    setBusy(false);
    if (isFailure(answer)) {
      write.note(answer);
      return;
    }
    write.note(null);
    setCreated(answer);
  };

  if (created !== null) {
    return (
      <Modal
        title={t('pipelines.invite.revealTitle')}
        open
        onOk={props.onClose}
        onCancel={props.onClose}
        okText={t('pipelines.invite.done')}
      >
        <InviteCodeReveal
          token={created.token}
          expiresAtEpochMillis={created.expiresAtEpochMillis}
        />
      </Modal>
    );
  }

  return (
    <Modal
      title={t('pipelines.grants.invite.create')}
      open
      onOk={() => void generate()}
      onCancel={props.onClose}
      confirmLoading={busy}
      okButtonProps={{ disabled: definitionId === '' }}
      okText={t('pipelines.invite.generate')}
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        <LocalWriteFailure failure={write.failure} onClose={write.clear} />
        <div>
          <Typography.Text>{t('pipelines.grants.invite.definition')}</Typography.Text>
          <EntitySelect
            value={definitionId}
            onChange={(next) => setDefinitionId(next as string)}
            fetch={definitionFetcher}
            placeholder={t('pipelines.grants.invite.definition')}
            ariaLabel={t('pipelines.grants.invite.definition')}
            allowClear
            style={{ width: '100%' }}
          />
        </div>
        <div>
          <Typography.Text>{t('pipelines.grants.invite.side')}</Typography.Text>
          <Radio.Group
            value={offeredSide}
            onChange={(event) => setOfferedSide(event.target.value as CrossTenantOfferedSide)}
            optionType="button"
            options={OFFERED_SIDES.map((side) => ({
              value: side,
              label: t(offeredSideKey(side)),
            }))}
          />
        </div>
        <InputNumber
          min={1}
          max={999}
          value={maxUses}
          onChange={(value) => setMaxUses(value ?? 1)}
          aria-label={t('pipelines.invite.maxUses')}
          style={{ width: '100%' }}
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
        <Alert type="info" title={t('pipelines.grants.invite.hint')} />
      </Space>
    </Modal>
  );
}

/** Paste a grant invite, preview the pairing, then pick this tenant's own definition on the opposite side. */
export function AcceptGrantInviteModal(props: {
  onClose: () => void;
  onDone: () => void;
  report: Reporter;
}) {
  const write = useLocalWriteFailure(props.report, 'pipeline-grants-accept');
  const [token, setToken] = useState('');
  const [preview, setPreview] = useState<InvitePreviewView | null>(null);
  const [localDefinitionId, setLocalDefinitionId] = useState('');
  const [accepted, setAccepted] = useState(false);
  const [busy, setBusy] = useState(false);

  const runPreview = async () => {
    write.clear();
    setPreview(null);
    setLocalDefinitionId('');
    setBusy(true);
    const answer = await previewCrossTenantInvite(token.trim());
    setBusy(false);
    if (isFailure(answer)) {
      write.note(answer);
      return;
    }
    write.note(null);
    setPreview(answer);
  };

  const redeem = async () => {
    setBusy(true);
    const answer = await redeemCrossTenantInvite({
      token: token.trim(),
      localDefinitionId: localDefinitionId === '' ? undefined : localDefinitionId,
    });
    setBusy(false);
    const failure = asInviteFailure(answer);
    if (failure !== null) {
      write.note(failure);
      return;
    }
    write.note(null);
    setAccepted(true);
  };

  // Whatever side the issuer offered, ours is the mirror of it - an upstream offer is answered downstream.
  const localLabel =
    preview?.remoteSide === 'DOWNSTREAM'
      ? t('pipelines.grants.accept.localUpstream')
      : t('pipelines.grants.accept.localDownstream');

  return (
    <Modal
      title={t('pipelines.grants.accept.title')}
      open
      onOk={() => (accepted ? props.onClose() : void redeem())}
      onCancel={props.onClose}
      confirmLoading={busy}
      okButtonProps={{
        disabled: preview === null || localDefinitionId === '' || busy || accepted,
      }}
      okText={accepted ? t('pipelines.invite.done') : t('pipelines.grants.accept.confirm')}
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        <LocalWriteFailure failure={write.failure} onClose={write.clear} />
        {accepted ? <Alert type="success" title={t('pipelines.grants.accept.success')} /> : null}
        <label htmlFor="grant-invite-token">
          {t('pipelines.invite.token')}
          <Input
            id="grant-invite-token"
            value={token}
            onChange={(event) => {
              setToken(event.target.value);
              setPreview(null);
              setLocalDefinitionId('');
            }}
            placeholder={t('pipelines.invite.token')}
            aria-label={t('pipelines.invite.token')}
          />
        </label>
        <Button
          onClick={() => void runPreview()}
          loading={busy}
          disabled={token.trim().length === 0}
        >
          {t('pipelines.invite.preview')}
        </Button>
        {preview === null ? (
          <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
            {t('pipelines.invite.emptyPreview')}
          </Typography.Text>
        ) : (
          <>
            <Space orientation="vertical" size={4}>
              <Typography.Text>
                {t('pipelines.invite.issuer')}：{preview.issuerTenantName}
              </Typography.Text>
              <Typography.Text>
                {t('pipelines.grants.accept.remoteDefinition')}：{preview.remoteResourceName}
              </Typography.Text>
              <Typography.Text>
                {t('pipelines.grants.accept.remoteSide')}：
                {preview.remoteSide === null ? '—' : t(offeredSideKey(preview.remoteSide))}
              </Typography.Text>
              <Typography.Text>
                {t('pipelines.invite.expires')}：
                {new Date(preview.expiresAtEpochMillis).toLocaleString()}
              </Typography.Text>
            </Space>
            <div>
              <Typography.Text>{localLabel}</Typography.Text>
              <EntitySelect
                value={localDefinitionId}
                onChange={(next) => setLocalDefinitionId(next as string)}
                fetch={definitionFetcher}
                placeholder={localLabel}
                ariaLabel={localLabel}
                allowClear
                disabled={preview === null}
                style={{ width: '100%' }}
              />
            </div>
          </>
        )}
      </Space>
    </Modal>
  );
}

/** The tenant-side mirror of §17.10.3: apply, approve the counterparty's mirror, or revoke. */
export function PipelineGrants(props: { report: Reporter; onBack: () => void }) {
  const permissions = usePermissions();
  const onReadFailure = props.report('pipeline-grants-read');
  const onWriteFailure = props.report('pipeline-grants-write');
  const onReadFailureRef = useRef(onReadFailure);
  onReadFailureRef.current = onReadFailure;
  const [direction, setDirection] = useState<PipelineGrantDirection>('INBOUND');
  const [readFailure, setReadFailure] = useReadFailure();
  const [page, setPage] = useState<Page<PipelineGrantView> | null>(null);
  const [current, setCurrent] = useState(1);
  const [size, setSize] = useState(DEFAULT_PAGE_SIZE);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState<string | null>(null);
  const [creating, setCreating] = useState(false);
  const [inviting, setInviting] = useState(false);
  const [accepting, setAccepting] = useState(false);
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
  // The direct-creation form belongs to a platform administrator, who can see the cross-tenant directory;
  // everyone else mints an invite code instead of naming the counterparty.
  const [definitions, setDefinitions] = useState<PipelineDefinitionSummaryView[]>([]);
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
  }, [direction, current, size, setReadFailure]);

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

  const act = useCallback(
    async (grant: PipelineGrantView, action: 'approve' | 'revoke') => {
      setBusy(grant.id);
      const answer =
        action === 'approve'
          ? await approvePipelineGrant(grant.id)
          : await revokePipelineGrant(grant.id);
      setBusy(null);
      if (isFailure(answer)) return onWriteFailure(answer);
      onWriteFailure(null);
      await reload();
    },
    [onWriteFailure, reload],
  );

  const columns = useMemo(
    () => [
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
    ],
    [t, grantDirectionKey, grantScopeKey, grantStateKey, timeText, busy, act],
  );

  return (
    <Card>
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <Space wrap>
          <Button icon={<ArrowLeftOutlined aria-hidden="true" />} onClick={props.onBack}>
            {t('pipelines.title')}
          </Button>
          <h2 className="lp-detail-title">{t('pipelines.grants.title')}</h2>
          <Can action="MANAGE_PIPELINE_GRANTS">
            <Space wrap>
              {mayPickCounterparty ? (
                <Button type="primary" icon={<PlusOutlined />} onClick={open}>
                  {t('pipelines.grants.create')}
                </Button>
              ) : null}
              <Button
                type={mayPickCounterparty ? 'default' : 'primary'}
                icon={<PlusOutlined />}
                onClick={() => setInviting(true)}
              >
                {t('pipelines.grants.invite.create')}
              </Button>
              <Button onClick={() => setAccepting(true)}>
                {t('pipelines.grants.accept.title')}
              </Button>
            </Space>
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
        <Can action="MANAGE_PIPELINE_GRANTS">
          <IssuedInvitesCard report={props.report} onChanged={() => void refresh()} />
        </Can>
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
            </label>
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
        {inviting ? (
          <CreateGrantInviteModal
            report={props.report}
            onClose={() => setInviting(false)}
            onDone={() => {
              setInviting(false);
              void refresh();
            }}
          />
        ) : null}
        {accepting ? (
          <AcceptGrantInviteModal
            report={props.report}
            onClose={() => setAccepting(false)}
            onDone={() => {
              setAccepting(false);
              void refresh();
            }}
          />
        ) : null}
      </Space>
    </Card>
  );
}

/** One side of the grant. Whichever side belongs to this tenant is chosen from its pipeline catalogue by
 *  name; the counterparty's side has no readable directory and stays an input, labelled as such. */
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
