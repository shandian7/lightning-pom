import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import { Button, Collapse, Input, Select, Space, Switch, Typography } from 'antd';
import { useMemo, useState } from 'react';
import type {
  Agent,
  AlertChannelView,
  AssetView,
  BuildConfigView,
  Member,
  PipelineDefinitionSummaryView,
  PipelineStageConfig,
  PipelineStageWrite,
  ScriptView,
} from '../../api/api';
import { t, type MessageKey } from '../../i18n/i18n';
import { EDGE_WHEN_OPTIONS, isTerminalEdgeWhen } from './graphModel';

export type References = {
  builds: BuildConfigView[];
  scripts: ScriptView[];
  agents: Agent[];
  channels: AlertChannelView[];
  /** Approver candidates. A failed member read is carried rather than thrown: it dims this picker only,
   *  while a hard failure here would take the build/script pickers down with it. */
  members: Member[];
  membersFailed: boolean;
  pipelines: PipelineDefinitionSummaryView[];
  assets: AssetView[];
};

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
            <Input
              aria-label={t('pipelines.root')}
              placeholder={t('pipelines.root')}
              value={target.rootId}
              onChange={(event) =>
                updateConfig(index, {
                  targets: targets.map((row, i) =>
                    i === targetIndex ? { ...row, rootId: event.target.value } : row,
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

function JsonMapInput(props: {
  label: string;
  value?: Record<string, string>;
  onChange: (value: Record<string, string>) => void;
}) {
  const incoming = useMemo(() => JSON.stringify(props.value ?? {}), [props.value]);
  const [text, setText] = useState(() => JSON.stringify(props.value ?? {}, null, 2));
  const [source, setSource] = useState(incoming);
  const [invalid, setInvalid] = useState(false);
  if (incoming !== source) {
    setSource(incoming);
    setText(JSON.stringify(props.value ?? {}, null, 2));
    setInvalid(false);
  }
  return (
    <>
      <Typography.Text>{props.label}</Typography.Text>
      <Input.TextArea
        aria-label={props.label}
        status={invalid ? 'error' : undefined}
        value={text}
        onChange={(event) => {
          const raw = event.target.value;
          setText(raw);
          try {
            const value = JSON.parse(raw) as unknown;
            if (value && typeof value === 'object' && !Array.isArray(value)) {
              const record = value as Record<string, string>;
              setSource(JSON.stringify(record));
              props.onChange(record);
              setInvalid(false);
              return;
            }
            throw new Error('not an object');
          } catch {
            // A JSON object is the only shape this field can hold; say so here rather than at save time.
            setInvalid(true);
          }
        }}
      />
      {invalid ? (
        <Typography.Text type="danger">{t('pipelines.orchestration.invalidJson')}</Typography.Text>
      ) : null}
    </>
  );
}

export function JsonInput(props: {
  label: string;
  value: unknown;
  onChange: (value: unknown) => void;
}) {
  const incoming = useMemo(() => JSON.stringify(props.value ?? null), [props.value]);
  const [text, setText] = useState(() => JSON.stringify(props.value ?? null, null, 2));
  const [source, setSource] = useState(incoming);
  const [invalid, setInvalid] = useState(false);
  if (incoming !== source) {
    setSource(incoming);
    setText(JSON.stringify(props.value ?? null, null, 2));
    setInvalid(false);
  }
  return (
    <>
      <Typography.Text>{props.label}</Typography.Text>
      <Input.TextArea
        aria-label={props.label}
        value={text}
        status={invalid ? 'error' : undefined}
        onChange={(event) => {
          const raw = event.target.value;
          setText(raw);
          try {
            const value = JSON.parse(raw) as unknown;
            setSource(JSON.stringify(value));
            props.onChange(value);
            setInvalid(false);
          } catch {
            setInvalid(true);
          }
        }}
      />
      {invalid ? (
        <Typography.Text type="danger">{t('pipelines.orchestration.invalidJson')}</Typography.Text>
      ) : null}
    </>
  );
}

const JOIN_MODES = ['ALL', 'ANY', 'QUORUM'] as const;
const RETRY_BACKOFF = ['FIXED', 'EXPONENTIAL'] as const;
const RETRY_ON = ['FAILED', 'TIMEOUT', 'ABNORMAL'] as const;
const MATRIX_FAILURE_MODES = ['ALL', 'QUORUM', 'ANY'] as const;
const MATRIX_COLLECT = ['LIST', 'MAP', 'FIRST'] as const;
const REPEAT_MODES = ['FOR_EACH', 'WHILE'] as const;
const SUB_MODES = ['SYNC', 'ASYNC'] as const;
const OUTPUT_TYPES = ['STRING', 'NUMBER', 'BOOLEAN', 'JSON', 'SECRET'] as const;

export function StageOrchestrationEditor(props: {
  stage: PipelineStageWrite;
  index: number;
  stages: PipelineStageWrite[];
  references: References;
  updateStage: (index: number, patch: Partial<PipelineStageWrite>) => void;
}) {
  const { stage, index, stages, references, updateStage } = props;
  const upstreams = stages.slice(0, index);
  const patch = (value: Partial<PipelineStageWrite>) => updateStage(index, value);
  const dependsOn = stage.dependsOn ?? [];
  const retry = stage.retry;
  const matrix = stage.matrix;
  const repeat = stage.repeat;
  const subPipeline = stage.pipeline;
  const outputs = stage.outputs ?? [];
  return (
    <Space orientation="vertical" size={8} style={{ width: '100%' }}>
      <Typography.Text strong>{t('pipelines.orchestration.title')}</Typography.Text>

      <Typography.Text type="secondary">{t('pipelines.orchestration.dependsOn')}</Typography.Text>
      {dependsOn.map((dependency, dependencyIndex) => (
        // biome-ignore lint/suspicious/noArrayIndexKey: rows are fully controlled while editing and a row's identity is its position until it is removed.
        <Space key={`${dependency.stageKey}-${dependencyIndex}`} wrap>
          <Select
            aria-label={t('pipelines.orchestration.upstream')}
            style={{ minWidth: 220 }}
            popupMatchSelectWidth={false}
            value={dependency.stageKey}
            options={upstreams.map((row) => ({ value: row.stageKey, label: row.stageKey }))}
            onChange={(value) =>
              patch({
                dependsOn: dependsOn.map((row, i) =>
                  i === dependencyIndex ? { ...row, stageKey: value } : row,
                ),
              })
            }
          />
          <Select
            aria-label={t('pipelines.orchestration.when')}
            style={{ minWidth: 150 }}
            popupMatchSelectWidth={false}
            value={isTerminalEdgeWhen(dependency.when) ? (dependency.when ?? null) : null}
            placeholder={t('pipelines.orchestration.expression')}
            options={EDGE_WHEN_OPTIONS.map((option) => ({
              value: option,
              label: t(`pipelines.graph.when.${option}` as MessageKey),
            }))}
            onChange={(value) =>
              patch({
                dependsOn: dependsOn.map((row, i) =>
                  i === dependencyIndex ? { ...row, when: value } : row,
                ),
              })
            }
          />
          {!isTerminalEdgeWhen(dependency.when) ? (
            <Input
              style={{ width: 260 }}
              value={dependency.when ?? ''}
              placeholder="${build.outputs.ok}"
              onChange={(event) =>
                patch({
                  dependsOn: dependsOn.map((row, i) =>
                    i === dependencyIndex ? { ...row, when: event.target.value } : row,
                  ),
                })
              }
            />
          ) : null}
          <Button
            danger
            size="small"
            icon={<DeleteOutlined />}
            onClick={() => patch({ dependsOn: dependsOn.filter((_, i) => i !== dependencyIndex) })}
          />
        </Space>
      ))}
      <Button
        size="small"
        disabled={upstreams.length === 0}
        icon={<PlusOutlined />}
        onClick={() =>
          patch({
            dependsOn: [
              ...dependsOn,
              { stageKey: upstreams[upstreams.length - 1]?.stageKey ?? '', when: 'SUCCESS' },
            ],
          })
        }
      >
        {t('pipelines.orchestration.addDependency')}
      </Button>

      <Space wrap>
        <Space.Compact>
          <Space.Addon>{t('pipelines.orchestration.join')}</Space.Addon>
          <Select
            aria-label={t('pipelines.orchestration.join')}
            style={{ minWidth: 150 }}
            popupMatchSelectWidth={false}
            value={stage.join?.mode ?? 'ALL'}
            options={JOIN_MODES.map((mode) => ({
              value: mode,
              label: t(`pipelines.joinMode.${mode}`),
            }))}
            onChange={(mode) =>
              patch({
                join: {
                  mode: mode as 'ALL' | 'ANY' | 'QUORUM',
                  quorum: mode === 'QUORUM' ? (stage.join?.quorum ?? 2) : null,
                  cancelRemaining: stage.join?.cancelRemaining ?? false,
                },
              })
            }
          />
        </Space.Compact>
        {(stage.join?.mode ?? 'ALL') === 'QUORUM' ? (
          <Space.Compact>
            <Space.Addon>{t('pipelines.orchestration.quorum')}</Space.Addon>
            <Input
              aria-label={t('pipelines.orchestration.quorum')}
              type="number"
              style={{ width: 80 }}
              value={stage.join?.quorum ?? 2}
              onChange={(event) =>
                patch({
                  join: {
                    mode: 'QUORUM',
                    quorum: Number(event.target.value),
                    cancelRemaining: stage.join?.cancelRemaining ?? false,
                  },
                })
              }
            />
          </Space.Compact>
        ) : null}
        <Space>
          {t('pipelines.orchestration.cancelRemaining')}
          <Switch
            checked={stage.join?.cancelRemaining ?? false}
            onChange={(value) =>
              patch({
                join: {
                  mode: stage.join?.mode ?? 'ALL',
                  quorum: stage.join?.quorum ?? null,
                  cancelRemaining: value,
                },
              })
            }
          />
        </Space>
        <Space.Compact>
          <Space.Addon>{t('pipelines.orchestration.concurrencyKey')}</Space.Addon>
          <Input
            aria-label={t('pipelines.orchestration.concurrencyKey')}
            style={{ width: 200 }}
            value={stage.concurrencyKey ?? ''}
            onChange={(event) => patch({ concurrencyKey: event.target.value.trim() || null })}
          />
        </Space.Compact>
      </Space>

      <Space wrap>
        <Space.Compact>
          <Space.Addon>{t('pipelines.orchestration.stageCondition')}</Space.Addon>
          <Input
            aria-label={t('pipelines.orchestration.stageCondition')}
            style={{ width: 260 }}
            value={stage.when ?? ''}
            placeholder="${params.canary}"
            onChange={(event) => patch({ when: event.target.value.trim() || null })}
          />
        </Space.Compact>
      </Space>

      <Space wrap>
        <Space.Compact>
          <Space.Addon>{t('pipelines.orchestration.retry')}</Space.Addon>
          <Switch
            checked={retry != null}
            onChange={(value) =>
              patch({
                retry: value
                  ? {
                      maxAttempts: 2,
                      backoff: 'FIXED',
                      initialDelaySeconds: 5,
                      maxDelaySeconds: 60,
                      retryOn: ['FAILED'],
                    }
                  : null,
              })
            }
          />
        </Space.Compact>
        {retry ? (
          <>
            <Space.Compact>
              <Space.Addon>{t('pipelines.orchestration.maxAttempts')}</Space.Addon>
              <Input
                aria-label={t('pipelines.orchestration.maxAttempts')}
                type="number"
                style={{ width: 70 }}
                value={retry.maxAttempts}
                onChange={(event) =>
                  patch({
                    retry: { ...retry, maxAttempts: Number(event.target.value) },
                  })
                }
              />
            </Space.Compact>
            <Select
              aria-label={t('pipelines.orchestration.retry')}
              style={{ minWidth: 160 }}
              popupMatchSelectWidth={false}
              value={retry.backoff}
              options={RETRY_BACKOFF.map((mode) => ({
                value: mode,
                label: t(`pipelines.retryBackoff.${mode}`),
              }))}
              onChange={(backoff) =>
                patch({ retry: { ...retry, backoff: backoff as 'FIXED' | 'EXPONENTIAL' } })
              }
            />
            <Space.Compact>
              <Space.Addon>{t('pipelines.orchestration.initialDelay')}</Space.Addon>
              <Input
                aria-label={t('pipelines.orchestration.initialDelay')}
                type="number"
                style={{ width: 70 }}
                value={retry.initialDelaySeconds}
                onChange={(event) =>
                  patch({
                    retry: { ...retry, initialDelaySeconds: Number(event.target.value) },
                  })
                }
              />
            </Space.Compact>
            <Space.Compact>
              <Space.Addon>{t('pipelines.orchestration.maxDelay')}</Space.Addon>
              <Input
                aria-label={t('pipelines.orchestration.maxDelay')}
                type="number"
                style={{ width: 70 }}
                value={retry.maxDelaySeconds}
                onChange={(event) =>
                  patch({
                    retry: { ...retry, maxDelaySeconds: Number(event.target.value) },
                  })
                }
              />
            </Space.Compact>
            <Select
              aria-label={t('pipelines.orchestration.retry')}
              mode="multiple"
              style={{ minWidth: 180 }}
              popupMatchSelectWidth={false}
              value={retry.retryOn}
              options={RETRY_ON.map((mode) => ({
                value: mode,
                label: t(`pipelines.retryOn.${mode}`),
              }))}
              onChange={(retryOn) =>
                patch({
                  retry: {
                    ...retry,
                    retryOn: retryOn as Array<'FAILED' | 'TIMEOUT' | 'ABNORMAL'>,
                  },
                })
              }
            />
          </>
        ) : null}
      </Space>

      <Space wrap>
        <Space.Compact>
          <Space.Addon>{t('pipelines.orchestration.matrix')}</Space.Addon>
          <Switch
            checked={matrix != null}
            onChange={(value) =>
              patch({
                matrix: value
                  ? { axes: {}, maxInstances: 8, failureMode: 'ALL', collect: 'LIST' }
                  : null,
              })
            }
          />
        </Space.Compact>
        {matrix ? (
          <>
            <Space.Compact>
              <Space.Addon>{t('pipelines.orchestration.matrixMaxInstances')}</Space.Addon>
              <Input
                aria-label={t('pipelines.orchestration.matrixMaxInstances')}
                type="number"
                style={{ width: 70 }}
                value={matrix.maxInstances}
                onChange={(event) =>
                  patch({
                    matrix: { ...matrix, maxInstances: Number(event.target.value) },
                  })
                }
              />
            </Space.Compact>
            <Select
              aria-label={t('pipelines.orchestration.matrix')}
              style={{ minWidth: 150 }}
              popupMatchSelectWidth={false}
              value={matrix.failureMode}
              options={MATRIX_FAILURE_MODES.map((mode) => ({
                value: mode,
                label: t(`pipelines.matrixFailureMode.${mode}`),
              }))}
              onChange={(failureMode) =>
                patch({
                  matrix: {
                    ...matrix,
                    failureMode: failureMode as 'ALL' | 'QUORUM' | 'ANY',
                  },
                })
              }
            />
            <Select
              aria-label={t('pipelines.orchestration.matrix')}
              style={{ minWidth: 140 }}
              popupMatchSelectWidth={false}
              value={matrix.collect}
              options={MATRIX_COLLECT.map((mode) => ({
                value: mode,
                label: t(`pipelines.matrixCollect.${mode}`),
              }))}
              onChange={(collect) =>
                patch({
                  matrix: { ...matrix, collect: collect as 'LIST' | 'MAP' | 'FIRST' },
                })
              }
            />
          </>
        ) : null}
      </Space>
      {matrix ? (
        <Collapse
          size="small"
          items={[
            {
              key: 'matrix-json',
              label: t('pipelines.orchestration.jsonDetails'),
              children: (
                <Space wrap>
                  <JsonInput
                    label={t('pipelines.orchestration.matrixAxes')}
                    value={matrix.axes}
                    onChange={(value) =>
                      patch({
                        matrix: {
                          ...matrix,
                          axes: (value ?? {}) as Record<string, unknown>,
                        },
                      })
                    }
                  />
                  <JsonInput
                    label={t('pipelines.orchestration.matrixInclude')}
                    value={matrix.include ?? null}
                    onChange={(value) =>
                      patch({
                        matrix: {
                          ...matrix,
                          include: Array.isArray(value)
                            ? (value as Array<Record<string, unknown>>)
                            : undefined,
                        },
                      })
                    }
                  />
                  <JsonInput
                    label={t('pipelines.orchestration.matrixExclude')}
                    value={matrix.exclude ?? null}
                    onChange={(value) =>
                      patch({
                        matrix: {
                          ...matrix,
                          exclude: Array.isArray(value)
                            ? (value as Array<Record<string, unknown>>)
                            : undefined,
                        },
                      })
                    }
                  />
                </Space>
              ),
            },
          ]}
        />
      ) : null}

      <Space wrap>
        <Space.Compact>
          <Space.Addon>{t('pipelines.orchestration.repeat')}</Space.Addon>
          <Switch
            checked={repeat != null}
            onChange={(value) =>
              patch({
                repeat: value
                  ? { mode: 'FOR_EACH', maxIterations: 100, maxParallel: 1, failureMode: 'ALL' }
                  : null,
              })
            }
          />
        </Space.Compact>
        {repeat ? (
          <>
            <Select
              aria-label={t('pipelines.orchestration.repeat')}
              style={{ minWidth: 150 }}
              popupMatchSelectWidth={false}
              value={repeat.mode}
              options={REPEAT_MODES.map((mode) => ({
                value: mode,
                label: t(`pipelines.repeatMode.${mode}`),
              }))}
              onChange={(mode) =>
                patch({ repeat: { ...repeat, mode: mode as 'FOR_EACH' | 'WHILE' } })
              }
            />
            <Input
              aria-label="repeatItems"
              style={{ width: 220 }}
              placeholder={t('pipelines.orchestration.repeatItems')}
              value={repeat.items ?? ''}
              onChange={(event) =>
                patch({ repeat: { ...repeat, items: event.target.value || null } })
              }
            />
            <Input
              aria-label={t('pipelines.orchestration.expression')}
              style={{ width: 220 }}
              placeholder="${item.ready}"
              value={repeat.when ?? ''}
              onChange={(event) =>
                patch({ repeat: { ...repeat, when: event.target.value || null } })
              }
            />
            <Space.Compact>
              <Space.Addon>{t('pipelines.orchestration.repeatMaxIter')}</Space.Addon>
              <Input
                aria-label={t('pipelines.orchestration.repeatMaxIter')}
                type="number"
                style={{ width: 70 }}
                value={repeat.maxIterations}
                onChange={(event) =>
                  patch({
                    repeat: { ...repeat, maxIterations: Number(event.target.value) },
                  })
                }
              />
            </Space.Compact>
            <Space.Compact>
              <Space.Addon>{t('pipelines.orchestration.repeatMaxPar')}</Space.Addon>
              <Input
                aria-label={t('pipelines.orchestration.repeatMaxPar')}
                type="number"
                style={{ width: 70 }}
                value={repeat.maxParallel}
                onChange={(event) =>
                  patch({
                    repeat: { ...repeat, maxParallel: Number(event.target.value) },
                  })
                }
              />
            </Space.Compact>
            <Select
              aria-label={t('pipelines.orchestration.repeat')}
              style={{ minWidth: 150 }}
              popupMatchSelectWidth={false}
              value={repeat.failureMode}
              options={MATRIX_FAILURE_MODES.map((mode) => ({
                value: mode,
                label: t(`pipelines.matrixFailureMode.${mode}`),
              }))}
              onChange={(failureMode) =>
                patch({
                  repeat: {
                    ...repeat,
                    failureMode: failureMode as 'ALL' | 'QUORUM' | 'ANY',
                  },
                })
              }
            />
          </>
        ) : null}
      </Space>

      <Space wrap>
        <Space.Compact>
          <Space.Addon>{t('pipelines.orchestration.subPipeline')}</Space.Addon>
          <Switch
            checked={subPipeline != null}
            onChange={(value) =>
              patch({ pipeline: value ? { definitionId: '', mode: 'SYNC' } : null })
            }
          />
        </Space.Compact>
        {subPipeline ? (
          <>
            {/* A sub-pipeline is one of this tenant's own definitions - picking it by name beats asking
                for its UUID, and selecting one pins the version to latest unless set explicitly. */}
            <Select
              aria-label={t('pipelines.orchestration.subPipelineId')}
              style={{ minWidth: 260 }}
              showSearch
              popupMatchSelectWidth={false}
              value={subPipeline.definitionId || undefined}
              placeholder={t('pipelines.orchestration.subPipelineId')}
              options={references.pipelines.map((pipeline) => ({
                value: pipeline.id,
                label: `${pipeline.name} · v${pipeline.definitionVersion}`,
              }))}
              onChange={(definitionId) =>
                patch({
                  pipeline: { ...subPipeline, definitionId, version: null },
                })
              }
            />
            <Select
              aria-label={t('pipelines.orchestration.subPipeline')}
              style={{ minWidth: 130 }}
              popupMatchSelectWidth={false}
              value={subPipeline.mode}
              options={SUB_MODES.map((mode) => ({
                value: mode,
                label: t(`pipelines.subMode.${mode}`),
              }))}
              onChange={(mode) =>
                patch({ pipeline: { ...subPipeline, mode: mode as 'SYNC' | 'ASYNC' } })
              }
            />
            <Input
              aria-label={t('pipelines.orchestration.subPipelineVersion')}
              type="number"
              style={{ width: 90 }}
              placeholder={t('pipelines.orchestration.subPipelineVersion')}
              value={subPipeline.version ?? ''}
              onChange={(event) =>
                patch({
                  pipeline: {
                    ...subPipeline,
                    version: event.target.value ? Number(event.target.value) : null,
                  },
                })
              }
            />
            <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
              {t('pipelines.orchestration.subPipelineLatest')}
            </Typography.Text>
          </>
        ) : null}
      </Space>
      {subPipeline ? (
        <Collapse
          size="small"
          items={[
            {
              key: 'sub-pipeline-json',
              label: t('pipelines.orchestration.jsonDetails'),
              children: (
                <Space wrap>
                  <JsonInput
                    label={t('pipelines.orchestration.subParameters')}
                    value={subPipeline.parameters ?? {}}
                    onChange={(value) =>
                      patch({
                        pipeline: {
                          ...subPipeline,
                          parameters: (value ?? {}) as Record<string, string>,
                        },
                      })
                    }
                  />
                  <JsonInput
                    label={t('pipelines.orchestration.subOutputMapping')}
                    value={subPipeline.outputMapping ?? {}}
                    onChange={(value) =>
                      patch({
                        pipeline: {
                          ...subPipeline,
                          outputMapping: (value ?? {}) as Record<string, string>,
                        },
                      })
                    }
                  />
                  <JsonInput
                    label={t('pipelines.orchestration.subArtifactMapping')}
                    value={subPipeline.artifactMapping ?? {}}
                    onChange={(value) =>
                      patch({
                        pipeline: {
                          ...subPipeline,
                          artifactMapping: (value ?? {}) as Record<string, string>,
                        },
                      })
                    }
                  />
                </Space>
              ),
            },
          ]}
        />
      ) : null}

      <div>
        <Typography.Text strong>{t('pipelines.orchestration.outputs')}</Typography.Text>
        {outputs.map((output, outputIndex) => (
          <Space
            // biome-ignore lint/suspicious/noArrayIndexKey: output rows are unnamed while being typed, so position is the only stable identity.
            key={`${output.name}-${outputIndex}`}
            wrap
            style={{ marginTop: 'var(--lp-space-1)' }}
          >
            <Input
              aria-label={t('pipelines.orchestration.outputName')}
              style={{ width: 160 }}
              placeholder={t('pipelines.orchestration.outputName')}
              value={output.name}
              onChange={(event) =>
                patch({
                  outputs: outputs.map((row, i) =>
                    i === outputIndex ? { ...row, name: event.target.value } : row,
                  ),
                })
              }
            />
            <Select
              aria-label={t('pipelines.orchestration.outputs')}
              style={{ width: 130 }}
              popupMatchSelectWidth={false}
              value={output.type}
              options={OUTPUT_TYPES.map((type) => ({
                value: type,
                label: t(`pipelines.outputType.${type}`),
              }))}
              onChange={(type) =>
                patch({
                  outputs: outputs.map((row, i) =>
                    i === outputIndex
                      ? { ...row, type: type as (typeof OUTPUT_TYPES)[number] }
                      : row,
                  ),
                })
              }
            />
            <Input
              aria-label={t('pipelines.orchestration.outputFrom')}
              style={{ width: 220 }}
              placeholder="${upstream.outputs.result}"
              value={output.from}
              onChange={(event) =>
                patch({
                  outputs: outputs.map((row, i) =>
                    i === outputIndex ? { ...row, from: event.target.value } : row,
                  ),
                })
              }
            />
            <Space>
              {t('pipelines.orchestration.secretFlag')}
              <Switch
                aria-label={t('pipelines.orchestration.secretFlag')}
                checked={output.secret}
                onChange={(value) =>
                  patch({
                    outputs: outputs.map((row, i) =>
                      i === outputIndex ? { ...row, secret: value } : row,
                    ),
                  })
                }
              />
            </Space>
            <Button
              danger
              size="small"
              icon={<DeleteOutlined />}
              onClick={() => patch({ outputs: outputs.filter((_, i) => i !== outputIndex) })}
            />
          </Space>
        ))}
        <Button
          size="small"
          icon={<PlusOutlined />}
          style={{ marginTop: 'var(--lp-space-1)' }}
          onClick={() =>
            patch({
              outputs: [
                ...outputs,
                { name: '', type: 'STRING', from: '', secret: false, collect: 'LIST' },
              ],
            })
          }
        >
          {t('pipelines.orchestration.addOutput')}
        </Button>
      </div>
    </Space>
  );
}
