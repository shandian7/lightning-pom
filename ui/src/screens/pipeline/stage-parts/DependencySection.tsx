// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import { Button, Input, Select, Space, Typography } from 'antd';
import type { PipelineStageWrite } from '../../../api/api';
import { t, type MessageKey } from '../../../i18n/i18n';
import { EDGE_WHEN_OPTIONS, isTerminalEdgeWhen } from '../graphModel';
import type { PatchStage } from './types';

export function DependencySection(props: {
  stage: PipelineStageWrite;
  index: number;
  stages: PipelineStageWrite[];
  patch: PatchStage;
}) {
  const { stage, index, stages, patch } = props;
  const upstreams = stages.slice(0, index);
  const dependsOn = stage.dependsOn ?? [];
  return (
    <>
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
    </>
  );
}
