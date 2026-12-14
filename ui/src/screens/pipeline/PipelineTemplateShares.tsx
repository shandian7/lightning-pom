import { ReloadOutlined } from '@ant-design/icons';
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
  Tag,
  Typography,
} from 'antd';
import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  approvePipelineTemplateShare,
  createPipelineTemplateShare,
  isFailure,
  listPipelineTemplateShares,
  listPlatformTenants,
  revokePipelineTemplateShare,
  type Failure,
  type Page,
  type PipelineTemplateShareScope,
  type PipelineTemplateShareState,
  type PipelineTemplateShareView,
  type PipelineTemplateSummaryView,
  type PlatformTenantView,
} from '../../api/api';
import {
  createCrossTenantInvite,
  previewCrossTenantInvite,
  redeemCrossTenantInvite,
  type InviteCreatedView,
  type InvitePreviewView,
} from '../../api/crossTenantInvites';
import type { Reporter } from '../../components/FailureAlert';
import { IdentifierText } from '../../components/IdentifierText';
import { InlineFailures } from '../../components/InlineFailures';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { ReadableTable } from '../../components/ReadableTable';
import { escalatedFailure } from '../../components/failurePolicy';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { t } from '../../i18n/i18n';
import { Can, usePermissions } from '../../permissions/PermissionProvider';
import { useReadFailure } from '../../hooks/useReadFailure';

const ALL_SCOPES: PipelineTemplateShareScope[] = ['READ', 'INSTANTIATE'];

function stateOf(share: PipelineTemplateShareView): PipelineTemplateShareState {
  if (!share.enabled) return 'REVOKED';
  if (share.expiresAtEpochMillis != null && share.expiresAtEpochMillis <= Date.now()) {
    return 'EXPIRED';
  }
  return share.approved ? 'APPROVED' : 'PENDING';
}

/**
 * A redeemed invite's view carries its own `kind` discriminator, which is also the marker `isFailure`
 * looks for. The contract's Failure always has a message and the view never does, so that field - not
 * `kind` - is what tells a successful redemption from a refusal here.
 */
export function asInviteFailure(answer: unknown): Failure | null {
  return isFailure(answer) && 'message' in answer ? answer : null;
}

/**
 * The one place a plaintext invite code exists. Both flows show it here exactly once: the create answer is
 * the only copy the server ever returns, so the sentence under it is not decoration - losing the code means
 * minting another one.
 */
export function InviteCodeReveal(props: { token: string; expiresAtEpochMillis: number }) {
  const [copied, setCopied] = useState(false);
  const copy = async () => {
    try {
      await navigator.clipboard.writeText(props.token);
      setCopied(true);
    } catch {
      // A refused clipboard leaves the code selectable on screen and antd's own copy affordance in place.
    }
  };
  return (
    <Space orientation="vertical" size={12} style={{ width: '100%' }}>
      <Alert
        type="warning"
        title={t('pipelines.invite.revealTitle')}
        description={t('pipelines.invite.revealBody')}
      />
      <Typography.Text code copyable={{ text: props.token }}>
        {props.token}
      </Typography.Text>
      <Space>
        <Button onClick={() => void copy()}>
          {copied ? t('pipelines.invite.copied') : t('pipelines.invite.copy')}
        </Button>
        <span>
          {t('pipelines.invite.expires')}：{new Date(props.expiresAtEpochMillis).toLocaleString()}
        </span>
      </Space>
    </Space>
  );
}

/** The owner side of §17.10.4. A platform administrator keeps the directory picker; everyone else mints an
 *  invite code and hands it to the counterparty, who pastes it to accept. */
export function ShareTemplateModal(props: {
  template: PipelineTemplateSummaryView;
  onClose: () => void;
  onDone: () => void;
  report: Reporter;
}) {
  const permissions = usePermissions();
  const onWriteFailure = props.report('pipeline-template-shares-write');
  const inviteWrite = useLocalWriteFailure(props.report, 'pipeline-template-shares-invite');
  const mayPickCounterparty = permissions.permissions?.platformAdmin === true;
  const [platformTenants, setPlatformTenants] = useState<PlatformTenantView[]>([]);
  const [granteeTenantId, setGranteeTenantId] = useState('');
  const [scopes, setScopes] = useState<PipelineTemplateShareScope[]>(['READ']);
  const [expiresInHours, setExpiresInHours] = useState<number | null>(null);
  const [maxUses, setMaxUses] = useState(1);
  const [created, setCreated] = useState<InviteCreatedView | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    if (!mayPickCounterparty) return undefined;
    let alive = true;
    void listPlatformTenants().then((answer) => {
      if (alive && !isFailure(answer)) setPlatformTenants(answer);
    });
    return () => {
      alive = false;
    };
  }, [mayPickCounterparty]);

  const submit = async () => {
    setBusy(true);
    if (mayPickCounterparty) {
      const answer = await createPipelineTemplateShare(props.template.id, {
        granteeTenantId: granteeTenantId.trim(),
        scopes,
        expiresAtEpochMillis:
          expiresInHours == null ? null : Date.now() + expiresInHours * 60 * 60 * 1000,
      });
      setBusy(false);
      if (isFailure(answer)) return onWriteFailure(answer);
      onWriteFailure(null);
      props.onDone();
      return;
    }
    const answer = await createCrossTenantInvite({
      inviteType: 'TEMPLATE_SHARE',
      resourceId: props.template.id,
      maxUses,
      expiresAtEpochMillis:
        expiresInHours == null ? undefined : Date.now() + expiresInHours * 60 * 60 * 1000,
    });
    setBusy(false);
    if (isFailure(answer)) return inviteWrite.note(answer);
    inviteWrite.note(null);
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

  const canSubmit = mayPickCounterparty
    ? granteeTenantId.trim().length > 0 && scopes.length > 0
    : maxUses >= 1;

  return (
    <Modal
      title={`${mayPickCounterparty ? t('pipelines.shares.share') : t('pipelines.shares.invite.create')} · ${props.template.name}`}
      open
      onOk={() => void submit()}
      onCancel={props.onClose}
      confirmLoading={busy}
      okButtonProps={{ disabled: !canSubmit }}
      okText={mayPickCounterparty ? undefined : t('pipelines.invite.generate')}
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        <LocalWriteFailure failure={inviteWrite.failure} onClose={inviteWrite.clear} />
        {mayPickCounterparty ? (
          <Select
            showSearch
            popupMatchSelectWidth={false}
            style={{ width: '100%' }}
            value={granteeTenantId || undefined}
            options={platformTenants.map((tenant) => ({
              value: tenant.tenantId,
              label: `${tenant.displayName} (${tenant.tenantId})`,
            }))}
            onChange={(value) => setGranteeTenantId(value)}
            placeholder={t('pipelines.shares.grantee')}
            aria-label={t('pipelines.shares.grantee')}
          />
        ) : (
          <>
            <InputNumber
              min={1}
              max={999}
              value={maxUses}
              onChange={(value) => setMaxUses(value ?? 1)}
              aria-label={t('pipelines.invite.maxUses')}
              style={{ width: '100%' }}
            />
            <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
              {t('pipelines.shares.invite.hint')}
            </Typography.Text>
          </>
        )}
        {mayPickCounterparty ? (
          <Checkbox.Group
            value={scopes}
            onChange={(value) => setScopes(value as PipelineTemplateShareScope[])}
            options={ALL_SCOPES.map((scope) => ({
              value: scope,
              label: t(`pipelines.shares.scope.${scope}`),
            }))}
          />
        ) : null}
        <InputNumber
          min={1}
          max={8760}
          value={expiresInHours}
          onChange={(value) => setExpiresInHours(value)}
          placeholder={t('pipelines.shares.expiresInHours')}
          style={{ width: '100%' }}
          aria-label={t('pipelines.shares.expiresInHours')}
        />
        <Alert type="info" title={t('pipelines.shares.hint')} />
      </Space>
    </Modal>
  );
}

/** Paste a code, see what accepting it would mean, then confirm. Nothing is typed but the code itself. */
export function AcceptShareInviteModal(props: {
  onClose: () => void;
  onDone: () => void;
  report: Reporter;
}) {
  const write = useLocalWriteFailure(props.report, 'pipeline-template-shares-accept');
  const [token, setToken] = useState('');
  const [preview, setPreview] = useState<InvitePreviewView | null>(null);
  const [accepted, setAccepted] = useState(false);
  const [busy, setBusy] = useState(false);

  const runPreview = async () => {
    write.clear();
    setPreview(null);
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
    const answer = await redeemCrossTenantInvite({ token: token.trim() });
    setBusy(false);
    const failure = asInviteFailure(answer);
    if (failure !== null) {
      write.note(failure);
      return;
    }
    write.note(null);
    setAccepted(true);
  };

  return (
    <Modal
      title={t('pipelines.shares.accept.title')}
      open
      onOk={() => (accepted ? props.onClose() : void redeem())}
      onCancel={props.onClose}
      confirmLoading={busy}
      okButtonProps={{ disabled: preview === null || busy || accepted }}
      okText={accepted ? t('pipelines.invite.done') : t('pipelines.shares.accept.confirm')}
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        <LocalWriteFailure failure={write.failure} onClose={write.clear} />
        {accepted ? <Alert type="success" title={t('pipelines.shares.accept.success')} /> : null}
        <label htmlFor="share-invite-token">
          {t('pipelines.invite.token')}
          <Input
            id="share-invite-token"
            value={token}
            onChange={(event) => {
              setToken(event.target.value);
              setPreview(null);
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
          <Space orientation="vertical" size={4}>
            <Typography.Text>
              {t('pipelines.invite.issuer')}：{preview.issuerTenantName}
            </Typography.Text>
            <Typography.Text>
              {t('pipelines.shares.accept.template')}：{preview.remoteResourceName}
            </Typography.Text>
            <Typography.Text>
              {t('pipelines.invite.expires')}：
              {new Date(preview.expiresAtEpochMillis).toLocaleString()}
            </Typography.Text>
          </Space>
        )}
      </Space>
    </Modal>
  );
}

/** The library's cross-tenant area: incoming approvals, outgoing revocations, and the invite-code intake. */
export function PipelineTemplateShares(props: { report: Reporter }) {
  const onReadFailure = props.report('pipeline-template-shares-read');
  const onWriteFailure = props.report('pipeline-template-shares-write');
  const [direction, setDirection] = useState<'INBOUND' | 'OUTBOUND'>('INBOUND');
  const [readFailure, setReadFailure] = useReadFailure();
  const [page, setPage] = useState<Page<PipelineTemplateShareView> | null>(null);
  const [current, setCurrent] = useState(1);
  const [size, setSize] = useState(DEFAULT_PAGE_SIZE);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState<string | null>(null);
  const [accepting, setAccepting] = useState(false);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listPipelineTemplateShares(direction, undefined, current, size);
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
  }, [direction, current, size, onReadFailure, setReadFailure]);

  const { refresh, lastReadAt } = useLiveRefresh(reload);

  useEffect(() => {
    void refresh();
  }, [refresh]);

  const act = useCallback(
    async (share: PipelineTemplateShareView, action: 'approve' | 'revoke') => {
      setBusy(share.id);
      const answer =
        action === 'approve'
          ? await approvePipelineTemplateShare(share.id)
          : await revokePipelineTemplateShare(share.id);
      setBusy(null);
      if (isFailure(answer)) return onWriteFailure(answer);
      onWriteFailure(null);
      void refresh();
    },
    [onWriteFailure, refresh],
  );

  const columns = useMemo(
    () => [
      {
        title: t('pipelines.shares.template'),
        dataIndex: 'templateId',
        key: 'templateId',
        // The template's name leads; the id stays one hover and one click away for the ticket it gets quoted in.
        render: (value: string, row: PipelineTemplateShareView) => (
          <IdentifierText id={value} label={row.templateName} copyable />
        ),
      },
      {
        title: t('pipelines.shares.counterparty'),
        key: 'counterparty',
        render: (_: unknown, row: PipelineTemplateShareView) => {
          // Whoever the other side is, the name leads when this deployment knows it.
          const inbound = direction === 'INBOUND';
          const tenant = inbound ? row.tenantId : row.granteeTenantId;
          const name = inbound ? row.tenantName : row.granteeTenantName;
          return <IdentifierText id={tenant} label={name} copyable />;
        },
      },
      {
        title: t('pipelines.shares.scopes'),
        key: 'scopes',
        render: (_: unknown, row: PipelineTemplateShareView) =>
          row.scopes.map((scope) => <Tag key={scope}>{t(`pipelines.shares.scope.${scope}`)}</Tag>),
      },
      {
        title: t('pipelines.shares.state'),
        key: 'state',
        render: (_: unknown, row: PipelineTemplateShareView) => {
          const state = stateOf(row);
          const colour =
            state === 'APPROVED'
              ? 'green'
              : state === 'PENDING'
                ? 'gold'
                : state === 'EXPIRED'
                  ? 'orange'
                  : 'red';
          return <Tag color={colour}>{t(`pipelines.shares.state.${state}`)}</Tag>;
        },
      },
      {
        title: t('pipelines.shares.expires'),
        key: 'expires',
        render: (_: unknown, row: PipelineTemplateShareView) =>
          row.expiresAtEpochMillis == null
            ? '—'
            : new Date(row.expiresAtEpochMillis).toLocaleString(),
      },
      {
        title: t('common.actions'),
        key: 'actions',
        render: (_: unknown, row: PipelineTemplateShareView) => {
          const state = stateOf(row);
          return (
            <Can action="MANAGE_PIPELINE_TEMPLATES">
              <Space wrap>
                {direction === 'INBOUND' && state === 'PENDING' ? (
                  <Popconfirm
                    title={t('pipelines.shares.approveConfirm')}
                    description={t('pipelines.shares.approveConfirmBody')}
                    okText={t('pipelines.shares.approve')}
                    cancelText={t('common.rethink')}
                    onConfirm={() => void act(row, 'approve')}
                  >
                    <Button type="primary" loading={busy === row.id}>
                      {t('pipelines.shares.approve')}
                    </Button>
                  </Popconfirm>
                ) : null}
                {state === 'PENDING' || state === 'APPROVED' ? (
                  <Popconfirm
                    title={t('pipelines.shares.revokeConfirm')}
                    description={t('pipelines.shares.revokeConfirmBody')}
                    okText={t('pipelines.shares.revoke')}
                    cancelText={t('common.rethink')}
                    okButtonProps={{ danger: true }}
                    onConfirm={() => void act(row, 'revoke')}
                  >
                    <Button danger loading={busy === row.id}>
                      {t('pipelines.shares.revoke')}
                    </Button>
                  </Popconfirm>
                ) : null}
              </Space>
            </Can>
          );
        },
      },
    ],
    [t, direction, stateOf, act, busy],
  );

  return (
    <Card>
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <Space wrap>
          <h2 className="lp-detail-title">{t('pipelines.shares.title')}</h2>
          <Radio.Group
            value={direction}
            onChange={(event) => {
              setDirection(event.target.value as 'INBOUND' | 'OUTBOUND');
              setCurrent(1);
            }}
            options={[
              { value: 'INBOUND', label: t('pipelines.shares.incoming') },
              { value: 'OUTBOUND', label: t('pipelines.shares.outgoing') },
            ]}
            optionType="button"
          />
          <Can action="MANAGE_PIPELINE_TEMPLATES">
            <Button onClick={() => setAccepting(true)}>{t('pipelines.shares.accept.title')}</Button>
          </Can>
          <Button icon={<ReloadOutlined />} loading={loading} onClick={() => void refresh()} />
          <span>{lastReadAt?.toLocaleString() ?? ''}</span>
        </Space>
        <InlineFailures failures={[readFailure]} onRetry={() => void refresh()} />
        <ReadableTable
          tableId="pipeline-template-shares"
          rowKey="id"
          loading={loading}
          reading={page?.records ?? null}
          unreadText={<Empty description={t('pipelines.shares.unread')} />}
          emptyText={<Empty description={t('pipelines.shares.empty')} />}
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
      </Space>
      {accepting ? (
        <AcceptShareInviteModal
          report={props.report}
          onClose={() => setAccepting(false)}
          onDone={() => {
            setAccepting(false);
            void refresh();
          }}
        />
      ) : null}
    </Card>
  );
}
