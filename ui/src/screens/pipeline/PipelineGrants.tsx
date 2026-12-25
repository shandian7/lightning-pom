// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ArrowLeftOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { Button, Card, Empty, Pagination, Select, Space, Typography } from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  approvePipelineGrant,
  isFailure,
  listPipelineGrants,
  listPlatformTenants,
  listPipelines,
  revokePipelineGrant,
  type Page,
  type PipelineDefinitionSummaryView,
  type PipelineGrantDirection,
  type PipelineGrantView,
  type PlatformTenantView,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { InlineFailures } from '../../components/InlineFailures';
import { ReadableTable } from '../../components/ReadableTable';
import { escalatedFailure } from '../../components/failurePolicy';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { t } from '../../i18n/i18n';
import { Can, usePermissions } from '../../permissions/PermissionProvider';
import { useReadFailure } from '../../hooks/useReadFailure';
import { AcceptGrantInviteModal, CreateGrantInviteModal } from './GrantInviteModals';
import { GrantCreateModal } from './GrantCreateModal';
import { useGrantColumns } from './grantColumns';
import { useGrantCreateForm } from './grantForm';
import { grantDirectionKey } from './i18n/labels';
import { IssuedInvitesCard } from './IssuedInvitesCard';

const DIRECTIONS: PipelineGrantDirection[] = ['INBOUND', 'OUTBOUND'];

/** The tenant-side mirror of §17.10.3: apply, approve the counterparty's mirror, or revoke. */
export function PipelineGrants(props: { onBack: () => void }) {
  const permissions = usePermissions();
  const onReadFailure = useReport('pipeline-grants-read');
  const onWriteFailure = useReport('pipeline-grants-write');
  const onReadFailureRef = useRef(onReadFailure);
  onReadFailureRef.current = onReadFailure;
  const [direction, setDirection] = useState<PipelineGrantDirection>('INBOUND');
  const [readFailure, setReadFailure] = useReadFailure();
  const [page, setPage] = useState<Page<PipelineGrantView> | null>(null);
  const [current, setCurrent] = useState(1);
  const [size, setSize] = useState(DEFAULT_PAGE_SIZE);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState<string | null>(null);
  const [inviting, setInviting] = useState(false);
  const [accepting, setAccepting] = useState(false);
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

  const form = useGrantCreateForm({ direction, onCreated: reload });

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

  const columns = useGrantColumns({ busy, act });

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
                <Button type="primary" icon={<PlusOutlined />} onClick={form.open}>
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
          <IssuedInvitesCard onChanged={() => void refresh()} />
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
        <GrantCreateModal
          creating={form.creating}
          busy={form.busy}
          formDirection={form.formDirection}
          onFormDirectionChange={form.setFormDirection}
          counterpartyTenantId={form.counterpartyTenantId}
          onCounterpartyTenantIdChange={form.setCounterpartyTenantId}
          upstreamDefinitionId={form.upstreamDefinitionId}
          onUpstreamDefinitionIdChange={form.setUpstreamDefinitionId}
          downstreamDefinitionId={form.downstreamDefinitionId}
          onDownstreamDefinitionIdChange={form.setDownstreamDefinitionId}
          scopes={form.scopes}
          onScopesChange={form.setScopes}
          expiresInHours={form.expiresInHours}
          onExpiresInHoursChange={form.setExpiresInHours}
          enabled={form.enabled}
          onEnabledChange={form.setEnabled}
          definitions={definitions}
          platformTenants={platformTenants}
          createWrite={form.createWrite}
          canSubmit={form.canSubmit}
          onSubmit={form.submit}
          onCancel={form.requestCloseCreate}
        />
        {inviting ? (
          <CreateGrantInviteModal
            onClose={() => setInviting(false)}
            onDone={() => {
              setInviting(false);
              void refresh();
            }}
          />
        ) : null}
        {accepting ? (
          <AcceptGrantInviteModal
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

export { AcceptGrantInviteModal, CreateGrantInviteModal } from './GrantInviteModals';
