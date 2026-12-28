// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Input, InputNumber, Modal, Select, Space, Switch, Typography } from 'antd';
import { t } from '../../i18n/i18n';
import { onBusyKey, runStatusKey } from './i18n/labels';
import { CHAIN_STATUSES, type PipelineChainsModel } from './usePipelineChains';

export function ChainEditorModal(props: { chain: PipelineChainsModel }) {
  const chain = props.chain;
  const { grants, definitions, definitionId, grantId, downstreamDefinitionId } = chain;
  return (
    <Modal
      title={chain.editing === 'new' ? t('pipelines.chains.create') : t('pipelines.chains.edit')}
      open={chain.editing != null}
      onOk={() => void chain.save()}
      onCancel={() => chain.setEditing(null)}
      confirmLoading={chain.busy}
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
              const grant = grants.find((item) => item.id === next);
              chain.patchForm(
                grant
                  ? { grantId: next, downstreamDefinitionId: grant.downstreamDefinitionId }
                  : { grantId: next },
              );
            }}
            options={chain.selectableGrants.map((grant) => ({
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
            onChange={(value) => chain.patchForm({ downstreamDefinitionId: value })}
            options={definitions.map((definition) => ({
              value: definition.id,
              label: definition.name,
              disabled: definition.id === definitionId,
            }))}
          />
        </label>
        <label htmlFor="chain-status">
          {t('pipelines.chains.onStatus')}
          <Select
            id="chain-status"
            style={{ width: '100%' }}
            value={chain.onStatus}
            onChange={(value) => chain.patchForm({ onStatus: value })}
            options={CHAIN_STATUSES.map((status) => ({
              value: status,
              label: t(runStatusKey(status)),
            }))}
          />
        </label>
        <label htmlFor="chain-when">
          {t('pipelines.chains.when')}
          <Input.TextArea
            id="chain-when"
            value={chain.whenExpression}
            onChange={(event) => chain.patchForm({ whenExpression: event.target.value })}
            placeholder="outputs.deploy == 'success'"
            autoSize={{ minRows: 2, maxRows: 4 }}
          />
        </label>
        <label htmlFor="chain-mapping">
          {t('pipelines.chains.mapping')}
          <Input.TextArea
            id="chain-mapping"
            value={chain.parameterMapping}
            onChange={(event) => chain.patchForm({ parameterMapping: event.target.value })}
            autoSize={{ minRows: 3, maxRows: 6 }}
          />
        </label>
        <Space wrap>
          <label htmlFor="chain-busy">
            {t('pipelines.chains.onBusy')}
            <Select
              id="chain-busy"
              value={chain.onBusy}
              onChange={(value) => chain.patchForm({ onBusy: value })}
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
              value={chain.queueTtlSeconds}
              onChange={(value) => chain.patchForm({ queueTtlSeconds: value ?? 3600 })}
            />
          </label>
          <span>{t('pipelines.enabled')}</span>
          <Switch
            checked={chain.enabled}
            onChange={(value) => chain.patchForm({ enabled: value })}
          />
        </Space>
      </Space>
    </Modal>
  );
}
