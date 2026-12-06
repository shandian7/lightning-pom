import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import { Button, Input, Select, Space, Switch, Typography } from 'antd';
import type { AssetView, PipelineStageConfig, PipelineStageWrite } from '../../../api/api';
import { t } from '../../../i18n/i18n';
import { FileRootSelect } from '../../../components/selectors/domainSelectors';
import { JsonMapInput } from './common';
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
  const upstreams = props.stages.slice(0, index).filter((candidate) => candidate.kind === 'BUILD');
  if (stage.kind === 'BUILD') {
    return (
      <Select
        aria-label={t('pipelines.buildConfig')}
        style={{ width: '100%' }}
        placeholder={t('pipelines.buildConfig')}
        value={stage.config.buildConfigId}
        options={references.builds.map((build) => ({ value: build.id, label: build.name }))}
        onChange={(buildConfigId) => updateConfig(index, { buildConfigId })}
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
          value={stage.config.scriptId}
          options={references.scripts.map((script) => ({ value: script.id, label: script.name }))}
          onChange={(scriptId) => updateConfig(index, { scriptId })}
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
              agentId: agentIds.length === 1 ? agentIds[0] : null,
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
    const targets = stage.config.targets ?? [];
    return (
      <Space orientation="vertical" style={{ width: '100%' }}>
        <Select
          aria-label={t('pipelines.configVersion')}
          style={{ width: '100%' }}
          value={stage.configVersion ?? 1}
          options={[
            { value: 1, label: 'v1' },
            { value: 2, label: 'v2' },
          ]}
          onChange={(configVersion) => updateStage(index, { configVersion })}
        />
        <Select
          mode="multiple"
          aria-label={t('pipelines.upstream')}
          style={{ width: '100%' }}
          placeholder={t('pipelines.upstream')}
          value={
            stage.config.upstreamStageKeys?.length
              ? stage.config.upstreamStageKeys
              : stage.config.upstreamStageKey
                ? [stage.config.upstreamStageKey]
                : []
          }
          options={upstreams.map((upstream) => ({
            value: upstream.stageKey,
            label: upstream.stageKey,
          }))}
          onChange={(upstreamStageKeys: string[]) =>
            updateConfig(index, {
              upstreamStageKey: upstreamStageKeys.length === 1 ? upstreamStageKeys[0] : null,
              upstreamStageKeys: upstreamStageKeys.length > 1 ? upstreamStageKeys : [],
            })
          }
        />
        {targets.map((target, targetIndex) => (
          <Space
            key={`${target.agentId}-${target.rootId}-${target.path}-${target.replaceExisting}`}
            wrap
          >
            {(stage.configVersion ?? 1) === 2 ? (
              <Select
                aria-label={t('pipelines.targetUpstream')}
                placeholder={t('pipelines.targetUpstream')}
                value={target.upstreamStageKey}
                options={(stage.config.upstreamStageKeys?.length
                  ? stage.config.upstreamStageKeys
                  : stage.config.upstreamStageKey
                    ? [stage.config.upstreamStageKey]
                    : []
                ).map((key) => ({ value: key, label: key }))}
                onChange={(upstreamStageKey) =>
                  updateConfig(index, {
                    targets: targets.map((row, i) =>
                      i === targetIndex ? { ...row, upstreamStageKey } : row,
                    ),
                  })
                }
              />
            ) : null}
            <Select
              aria-label={t('pipelines.agent')}
              placeholder={t('pipelines.agent')}
              value={target.agentId}
              options={references.agents.map((agent) => ({ value: agent.id, label: agent.name }))}
              onChange={(agentId) =>
                updateConfig(index, {
                  targets: targets.map((row, i) => (i === targetIndex ? { ...row, agentId } : row)),
                })
              }
            />
            <FileRootSelect
              agentId={target.agentId}
              ariaLabel={t('pipelines.root')}
              placeholder={t('pipelines.root')}
              value={target.rootId === '' ? undefined : target.rootId}
              initialOptions={
                target.rootId !== '' ? [{ value: target.rootId, label: target.rootId }] : undefined
              }
              onChange={(rootId) =>
                updateConfig(index, {
                  targets: targets.map((row, i) =>
                    i === targetIndex ? { ...row, rootId: String(rootId ?? '') } : row,
                  ),
                })
              }
            />
            <Input
              aria-label={t('pipelines.path')}
              placeholder={t('pipelines.path')}
              value={target.path}
              onChange={(event) =>
                updateConfig(index, {
                  targets: targets.map((row, i) =>
                    i === targetIndex ? { ...row, path: event.target.value } : row,
                  ),
                })
              }
            />
            <Switch
              checked={target.replaceExisting}
              onChange={(replaceExisting) =>
                updateConfig(index, {
                  targets: targets.map((row, i) =>
                    i === targetIndex ? { ...row, replaceExisting } : row,
                  ),
                })
              }
            />
            <Button
              danger
              aria-label={t('common.delete')}
              icon={<DeleteOutlined />}
              onClick={() =>
                updateConfig(index, { targets: targets.filter((_, i) => i !== targetIndex) })
              }
            />
          </Space>
        ))}
        <Button
          onClick={() =>
            updateConfig(index, {
              targets: [
                ...targets,
                {
                  agentId: references.agents[0]?.id ?? '',
                  rootId: '',
                  path: '',
                  replaceExisting: false,
                },
              ],
            })
          }
        >
          {t('pipelines.orchestration.addTarget')}
        </Button>
      </Space>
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
        value={stage.config.channelId}
        options={references.channels.map((channel) => ({ value: channel.id, label: channel.name }))}
        onChange={(channelId) => updateConfig(index, { channelId })}
      />
      <Select
        aria-label={t('pipelines.template')}
        style={{ width: '100%' }}
        placeholder={t('pipelines.template')}
        value={stage.config.templateId}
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
        onChange={(templateId) => updateConfig(index, { templateId })}
      />
      <JsonMapInput
        label={t('pipelines.variables')}
        value={stage.config.variables}
        onChange={(variables) => updateConfig(index, { variables })}
      />
    </Space>
  );
}

/** A script's secretRefs map an in-script name to one of this tenant's assets - the control plane resolves
 *  the value through `assets.find`. Picking the asset by name replaces a UUID that nobody can read or copy
 *  correctly, and the row shape keeps the free-form reference name next to its fixed target. */
function SecretRefRows(props: {
  value?: Record<string, string>;
  onChange: (value: Record<string, string>) => void;
  assets: AssetView[];
}) {
  const entries = Object.entries(props.value ?? {});
  const update = (next: Array<[string, string]>) => {
    props.onChange(Object.fromEntries(next.filter(([name]) => name.length > 0)));
  };
  return (
    <Space orientation="vertical" style={{ width: '100%' }}>
      <Typography.Text>{t('pipelines.secretRefs')}</Typography.Text>
      {entries.map(([name, assetId], rowIndex) => (
        // biome-ignore lint/suspicious/noArrayIndexKey: rows are fully controlled while editing and a row's identity is its position until the set is saved.
        <Space key={`${name}-${rowIndex}`} wrap style={{ width: '100%' }}>
          <Input
            aria-label={t('pipelines.secretRefs.key')}
            style={{ width: 180 }}
            value={name}
            onChange={(event) =>
              update(
                entries.map(([key, value], i) =>
                  i === rowIndex ? [event.target.value, value] : [key, value],
                ),
              )
            }
          />
          <Select
            aria-label={t('pipelines.secretRefs.asset')}
            style={{ minWidth: 240 }}
            showSearch
            popupMatchSelectWidth={false}
            value={assetId}
            options={props.assets.map((asset) => ({
              value: asset.id,
              label: `${asset.name} (${asset.host})`,
            }))}
            onChange={(next) =>
              update(
                entries.map(([key, value], i) => (i === rowIndex ? [key, next] : [key, value])),
              )
            }
          />
          <Button
            danger
            aria-label={t('common.delete')}
            icon={<DeleteOutlined />}
            onClick={() => update(entries.filter((_, i) => i !== rowIndex))}
          />
        </Space>
      ))}
      <Button size="small" icon={<PlusOutlined />} onClick={() => update([...entries, ['', '']])}>
        {t('pipelines.secretRefs.add')}
      </Button>
    </Space>
  );
}
