// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { DeleteOutlined } from '@ant-design/icons';
import { Button, Input, Select, Space, Switch } from 'antd';
import type { PipelineStageConfig, PipelineStageWrite } from '../../../api/api';
import { FileRootSelect } from '../../../components/selectors/domainSelectors';
import { t } from '../../../i18n/i18n';
import type { References } from './types';

export function ReleaseStageConfig(props: {
  stage: PipelineStageWrite;
  index: number;
  stages: PipelineStageWrite[];
  references: References;
  updateConfig: (index: number, patch: Partial<PipelineStageConfig>) => void;
  updateStage: (index: number, patch: Partial<PipelineStageWrite>) => void;
}) {
  const { stage, index, references, updateConfig, updateStage } = props;
  const upstreams = props.stages.slice(0, index).filter((candidate) => candidate.kind === 'BUILD');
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
            upstreamStageKey:
              (upstreamStageKeys.length === 1 ? upstreamStageKeys[0] : null) ?? null,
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
              value={target.upstreamStageKey ?? undefined}
              options={(stage.config.upstreamStageKeys?.length
                ? stage.config.upstreamStageKeys
                : stage.config.upstreamStageKey
                  ? [stage.config.upstreamStageKey]
                  : []
              ).map((key) => ({ value: key, label: key }))}
              onChange={(upstreamStageKey) =>
                updateConfig(index, {
                  targets: targets.map((row, i) =>
                    i === targetIndex
                      ? { ...row, upstreamStageKey: upstreamStageKey ?? null }
                      : row,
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
