// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Input, Select, Space, Typography } from 'antd';
import type { PipelineStageConfig, PipelineStageWrite } from '../../../api/api';
import { t } from '../../../i18n/i18n';
import { JsonMapInput } from './common';
import { ReleaseStageConfig } from './ReleaseStageConfig';
import { SecretRefRows } from './SecretRefRows';
import type { References } from './types';

export function StageConfigEditor(props: {
  stage: PipelineStageWrite;
  index: number;
  stages: PipelineStageWrite[];
  references: References;
  updateConfig: (index: number, patch: Partial<PipelineStageConfig>) => void;
  updateStage: (index: number, patch: Partial<PipelineStageWrite>) => void;
}) {
  const { stage, index, references, updateConfig, updateStage } = props;
  if (stage.kind === 'BUILD') {
    return (
      <Select
        aria-label={t('pipelines.buildConfig')}
        style={{ width: '100%' }}
        placeholder={t('pipelines.buildConfig')}
        value={stage.config.buildConfigId ?? undefined}
        options={references.builds.map((build) => ({ value: build.id, label: build.name }))}
        onChange={(buildConfigId) => updateConfig(index, { buildConfigId: buildConfigId ?? null })}
      />
    );
  }
  if (stage.kind === 'SCRIPT') {
    return (
      <Space orientation="vertical" style={{ width: '100%' }}>
        <Select
          aria-label={t('pipelines.script')}
          style={{ width: '100%' }}
          placeholder={t('pipelines.script')}
          value={stage.config.scriptId ?? undefined}
          options={references.scripts.map((script) => ({ value: script.id, label: script.name }))}
          onChange={(scriptId) => updateConfig(index, { scriptId: scriptId ?? null })}
        />
        <Select
          mode="multiple"
          aria-label={t('pipelines.agent')}
          style={{ width: '100%' }}
          placeholder={t('pipelines.agent')}
          value={stage.config.agentId ? [stage.config.agentId] : (stage.config.agentIds ?? [])}
          options={references.agents.map((agent) => ({ value: agent.id, label: agent.name }))}
          onChange={(agentIds: string[]) =>
            updateConfig(index, {
              agentId: (agentIds.length === 1 ? agentIds[0] : null) ?? null,
              agentIds: agentIds.length > 1 ? agentIds : [],
            })
          }
        />
        <JsonMapInput
          label={t('pipelines.variables')}
          value={stage.config.variables}
          onChange={(variables) => updateConfig(index, { variables })}
        />
        <SecretRefRows
          value={stage.config.secretRefs}
          onChange={(secretRefs) => updateConfig(index, { secretRefs })}
          assets={references.assets}
        />
        <JsonMapInput
          label={t('pipelines.environment')}
          value={stage.config.environment}
          onChange={(environment) => updateConfig(index, { environment })}
        />
      </Space>
    );
  }
  if (stage.kind === 'RELEASE') {
    return (
      <ReleaseStageConfig
        stage={stage}
        index={index}
        stages={props.stages}
        references={references}
        updateConfig={updateConfig}
        updateStage={updateStage}
      />
    );
  }
  if (stage.kind === 'APPROVAL') {
    return (
      <Space orientation="vertical" style={{ width: '100%' }}>
        <Typography.Text>{t('pipelines.approverIds')}</Typography.Text>
        {references.membersFailed ? (
          <Typography.Text type="warning">
            {t('pipelines.approval.membersUnavailable')}
          </Typography.Text>
        ) : null}
        {/* An approver is a member of this tenant, so picking one by name replaces a field that asked an
            operator to copy an opaque user id in by hand. */}
        <Select
          mode="multiple"
          aria-label={t('pipelines.approverIds')}
          style={{ width: '100%' }}
          value={stage.config.approverIds ?? []}
          options={references.members.map((member) => ({
            value: member.id,
            label: `${member.displayName || member.loginName} (${member.loginName})`,
          }))}
          onChange={(approverIds) => updateConfig(index, { approverIds })}
        />
        <Space.Compact>
          <Space.Addon>{t('pipelines.timeout')}</Space.Addon>
          <Input
            aria-label={t('pipelines.approvalTimeout')}
            type="number"
            min={1}
            max={86400}
            value={stage.config.approvalTimeoutSeconds ?? 3600}
            onChange={(event) =>
              updateConfig(index, { approvalTimeoutSeconds: Number(event.target.value) })
            }
          />
        </Space.Compact>
        <Typography.Text>{t('pipelines.approvalTimeoutAction')}</Typography.Text>
      </Space>
    );
  }
  return (
    <Space orientation="vertical" style={{ width: '100%' }}>
      <Select
        aria-label={t('pipelines.channel')}
        style={{ width: '100%' }}
        placeholder={t('pipelines.channel')}
        value={stage.config.channelId ?? undefined}
        options={references.channels.map((channel) => ({ value: channel.id, label: channel.name }))}
        onChange={(channelId) => updateConfig(index, { channelId: channelId ?? null })}
      />
      <Select
        aria-label={t('pipelines.template')}
        style={{ width: '100%' }}
        placeholder={t('pipelines.template')}
        value={stage.config.templateId ?? undefined}
        options={[
          {
            value: 'PIPELINE_RUN_RESULT',
            label: t('pipelines.notifyTemplate.PIPELINE_RUN_RESULT'),
          },
          {
            value: 'PIPELINE_RUN_FAILED',
            label: t('pipelines.notifyTemplate.PIPELINE_RUN_FAILED'),
          },
        ]}
        onChange={(templateId) => updateConfig(index, { templateId: templateId ?? null })}
      />
      <JsonMapInput
        label={t('pipelines.variables')}
        value={stage.config.variables}
        onChange={(variables) => updateConfig(index, { variables })}
      />
    </Space>
  );
}
