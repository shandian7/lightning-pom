// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import {
  Alert,
  Checkbox,
  Input,
  InputNumber,
  Modal,
  Select,
  Space,
  Switch,
  Typography,
} from 'antd';
import type {
  PipelineDefinitionSummaryView,
  PipelineGrantDirection,
  PipelineGrantScope,
  PlatformTenantView,
} from '../../api/api';
import type { Failure } from '../../api/api';
import { LocalWriteFailure } from '../../components/LocalWriteFailure';
import { t } from '../../i18n/i18n';
import { grantDirectionKey } from './i18n/labels';

const DIRECTIONS: PipelineGrantDirection[] = ['INBOUND', 'OUTBOUND'];
const SCOPES: PipelineGrantScope[] = [
  'TRIGGER',
  'CALL',
  'READ_STATUS',
  'READ_OUTPUT',
  'READ_ARTIFACT',
  'READ_LOG',
];

/** One side of the grant: the local side comes from the tenant's catalogue, the remote side is typed. */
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
          onChange={(value) => props.onChange(value ?? '')}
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

/** Direct cross-tenant grant creation dialog (platform administrators only). */
export function GrantCreateModal(props: {
  creating: boolean;
  busy: boolean;
  formDirection: PipelineGrantDirection;
  onFormDirectionChange: (value: PipelineGrantDirection) => void;
  counterpartyTenantId: string;
  onCounterpartyTenantIdChange: (value: string) => void;
  upstreamDefinitionId: string;
  onUpstreamDefinitionIdChange: (value: string) => void;
  downstreamDefinitionId: string;
  onDownstreamDefinitionIdChange: (value: string) => void;
  scopes: PipelineGrantScope[];
  onScopesChange: (scopes: PipelineGrantScope[]) => void;
  expiresInHours: number | null;
  onExpiresInHoursChange: (value: number | null) => void;
  enabled: boolean;
  onEnabledChange: (enabled: boolean) => void;
  definitions: PipelineDefinitionSummaryView[];
  platformTenants: PlatformTenantView[];
  createWrite: { failure: Failure | null; clear: () => void };
  canSubmit: boolean;
  onSubmit: () => Promise<void>;
  onCancel: () => void;
}) {
  const {
    creating,
    busy,
    formDirection,
    onFormDirectionChange,
    counterpartyTenantId,
    onCounterpartyTenantIdChange,
    upstreamDefinitionId,
    onUpstreamDefinitionIdChange,
    downstreamDefinitionId,
    onDownstreamDefinitionIdChange,
    scopes,
    onScopesChange,
    expiresInHours,
    onExpiresInHoursChange,
    enabled,
    onEnabledChange,
    definitions,
    platformTenants,
    createWrite,
    canSubmit,
    onSubmit,
    onCancel,
  } = props;
  return (
    <Modal
      title={t('pipelines.grants.create')}
      open={creating}
      onOk={() => void onSubmit()}
      onCancel={onCancel}
      confirmLoading={busy}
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
            onChange={onFormDirectionChange}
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
            onChange={(value) => onCounterpartyTenantIdChange(value ?? '')}
          />
        </label>
        <GrantDefinitionField
          id="grant-upstream"
          local={formDirection === 'OUTBOUND'}
          value={upstreamDefinitionId}
          definitions={definitions}
          onChange={onUpstreamDefinitionIdChange}
        />
        <GrantDefinitionField
          id="grant-downstream"
          local={formDirection === 'INBOUND'}
          value={downstreamDefinitionId}
          definitions={definitions}
          onChange={onDownstreamDefinitionIdChange}
        />
        <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
          {t('pipelines.grants.remoteHint')}
        </Typography.Text>
        <Checkbox.Group
          value={scopes}
          onChange={(values) => onScopesChange(values as PipelineGrantScope[])}
          options={SCOPES.map((scope) => ({
            value: scope,
            label: t(`pipelines.grants.scope.${scope}`),
          }))}
        />
        <InputNumber
          min={1}
          max={8760}
          value={expiresInHours}
          onChange={(value) => onExpiresInHoursChange(value)}
          placeholder={t('pipelines.grants.expiresInHours')}
          style={{ width: '100%' }}
          aria-label={t('pipelines.grants.expiresInHours')}
        />
        <Space>
          <span>{t('pipelines.enabled')}</span>
          <Switch checked={enabled} onChange={onEnabledChange} />
        </Space>
        <Alert type="info" title={t('pipelines.grants.hint')} />
      </Space>
    </Modal>
  );
}
