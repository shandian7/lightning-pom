// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Checkbox, InputNumber, Modal, Select, Space, Typography } from 'antd';
import { useEffect, useState } from 'react';
import {
  createPipelineTemplateShare,
  isFailure,
  listPlatformTenants,
  type PipelineTemplateShareScope,
  type PipelineTemplateSummaryView,
  type PlatformTenantView,
} from '../../api/api';
import { createCrossTenantInvite, type InviteCreatedView } from '../../api/crossTenantInvites';
import { useReport, useReporter } from '../../components/FailureReporter';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { t } from '../../i18n/i18n';
import { usePermissions } from '../../permissions/PermissionProvider';
import { InviteCodeReveal } from './inviteReveal';

const ALL_SCOPES: PipelineTemplateShareScope[] = ['READ', 'INSTANTIATE'];

/** The owner side of §17.10.4. A platform administrator keeps the directory picker; everyone else mints an
 *  invite code and hands it to the counterparty, who pastes it to accept. */
export function ShareTemplateModal(props: {
  template: PipelineTemplateSummaryView;
  onClose: () => void;
  onDone: () => void;
}) {
  const permissions = usePermissions();
  const onWriteFailure = useReport('pipeline-template-shares-write');
  const inviteWrite = useLocalWriteFailure(useReporter(), 'pipeline-template-shares-invite');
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
      ...(expiresInHours == null
        ? {}
        : { expiresAtEpochMillis: Date.now() + expiresInHours * 60 * 60 * 1000 }),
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
            onChange={(value) => setGranteeTenantId(value ?? '')}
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
