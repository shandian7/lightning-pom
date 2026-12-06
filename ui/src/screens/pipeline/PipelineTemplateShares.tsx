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
import { useCallback, useEffect, useState } from 'react';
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
import type { Reporter } from '../../components/FailureAlert';
import { IdentifierText } from '../../components/IdentifierText';
import { InlineFailures } from '../../components/InlineFailures';
import { ReadableTable } from '../../components/ReadableTable';
import { escalatedFailure } from '../../components/failurePolicy';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { t } from '../../i18n/i18n';
import { Can, usePermissions } from '../../permissions/PermissionProvider';

const ALL_SCOPES: PipelineTemplateShareScope[] = ['READ', 'INSTANTIATE'];

function stateOf(share: PipelineTemplateShareView): PipelineTemplateShareState {
  if (!share.enabled) return 'REVOKED';
  if (share.expiresAtEpochMillis != null && share.expiresAtEpochMillis <= Date.now()) {
    return 'EXPIRED';
  }
  return share.approved ? 'APPROVED' : 'PENDING';
}

/** The owner side of §17.10.4: name a tenant, pick scopes, optionally cap the validity. */
export function ShareTemplateModal(props: {
  template: PipelineTemplateSummaryView;
  onClose: () => void;
  onDone: () => void;
  report: Reporter;
}) {
  const permissions = usePermissions();
  const onWriteFailure = props.report('pipeline-template-shares-write');
  const mayPickCounterparty = permissions.permissions?.platformAdmin === true;
  const [platformTenants, setPlatformTenants] = useState<PlatformTenantView[]>([]);
  const [granteeTenantId, setGranteeTenantId] = useState('');
  const [scopes, setScopes] = useState<PipelineTemplateShareScope[]>(['READ']);
  const [expiresInHours, setExpiresInHours] = useState<number | null>(null);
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
  };

  return (
    <Modal
      title={`${t('pipelines.shares.share')} · ${props.template.name}`}
      open
      onOk={() => void submit()}
      onCancel={props.onClose}
      confirmLoading={busy}
      okButtonProps={{ disabled: granteeTenantId.trim().length === 0 || scopes.length === 0 }}
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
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
          // No cross-tenant directory exists for a normal owner, so the recipient stays a manual id until
          // the invite flow lands. The platform branch above is the picker.
          // ux-allow UX003: a Role.OWNER cannot enumerate tenants, so this id is typed until the invite flow replaces it
          <Input
            value={granteeTenantId}
            onChange={(event) => setGranteeTenantId(event.target.value)}
            placeholder={t('pipelines.shares.grantee')}
            aria-label={t('pipelines.shares.grantee')}
          />
        )}
        {!mayPickCounterparty ? (
          <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
            {t('pipelines.grants.counterpartyHint')}
          </Typography.Text>
        ) : null}
        <Checkbox.Group
          value={scopes}
          onChange={(value) => setScopes(value as PipelineTemplateShareScope[])}
          options={ALL_SCOPES.map((scope) => ({
            value: scope,
            label: t(`pipelines.shares.scope.${scope}`),
          }))}
        />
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

/** The library's cross-tenant area: incoming approvals and outgoing revocations. */
export function PipelineTemplateShares(props: { report: Reporter }) {
  const onReadFailure = props.report('pipeline-template-shares-read');
  const onWriteFailure = props.report('pipeline-template-shares-write');
  const [direction, setDirection] = useState<'INBOUND' | 'OUTBOUND'>('INBOUND');
  const [readFailure, setReadFailure] = useState<Failure | null>(null);
  const [page, setPage] = useState<Page<PipelineTemplateShareView> | null>(null);
  const [current, setCurrent] = useState(1);
  const [size, setSize] = useState(DEFAULT_PAGE_SIZE);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState<string | null>(null);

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
  }, [direction, current, size, onReadFailure]);

  const { refresh, lastReadAt } = useLiveRefresh(reload);

  useEffect(() => {
    void refresh();
  }, [refresh]);

  const act = async (share: PipelineTemplateShareView, action: 'approve' | 'revoke') => {
    setBusy(share.id);
    const answer =
      action === 'approve'
        ? await approvePipelineTemplateShare(share.id)
        : await revokePipelineTemplateShare(share.id);
    setBusy(null);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    void refresh();
  };

  const columns = [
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
  ];

  return (
    <Card>
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <Space wrap>
          <Typography.Title level={4}>{t('pipelines.shares.title')}</Typography.Title>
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
    </Card>
  );
}
