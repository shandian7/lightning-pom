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
              chain.setGrantId(next);
              const grant = grants.find((item) => item.id === next);
              if (grant) chain.setDownstreamDefinitionId(grant.downstreamDefinitionId);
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
            onChange={chain.setDownstreamDefinitionId}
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
            onChange={chain.setOnStatus}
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
            onChange={(event) => chain.setWhenExpression(event.target.value)}
            placeholder="outputs.deploy == 'success'"
            autoSize={{ minRows: 2, maxRows: 4 }}
          />
        </label>
        <label htmlFor="chain-mapping">
          {t('pipelines.chains.mapping')}
          <Input.TextArea
            id="chain-mapping"
            value={chain.parameterMapping}
            onChange={(event) => chain.setParameterMapping(event.target.value)}
            autoSize={{ minRows: 3, maxRows: 6 }}
          />
        </label>
        <Space wrap>
          <label htmlFor="chain-busy">
            {t('pipelines.chains.onBusy')}
            <Select
              id="chain-busy"
              value={chain.onBusy}
              onChange={chain.setOnBusy}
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
              onChange={(value) => chain.setQueueTtlSeconds(value ?? 3600)}
            />
          </label>
          <span>{t('pipelines.enabled')}</span>
          <Switch checked={chain.enabled} onChange={chain.setEnabled} />
        </Space>
      </Space>
    </Modal>
  );
}
