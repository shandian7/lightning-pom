// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Input, Select, Space, Switch } from 'antd';
import type { PipelineStageWrite } from '../../../api/api';
import { t } from '../../../i18n/i18n';
import { DependencySection } from './DependencySection';
import { RetrySection } from './RetrySection';
import type { PatchStage } from './types';

const JOIN_MODES = ['ALL', 'ANY', 'QUORUM'] as const;

export function DependencyRetrySections(props: {
  stage: PipelineStageWrite;
  index: number;
  stages: PipelineStageWrite[];
  patch: PatchStage;
}) {
  const { stage, index, stages, patch } = props;
  return (
    <>
      <DependencySection stage={stage} index={index} stages={stages} patch={patch} />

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

      <RetrySection stage={stage} patch={patch} />
    </>
  );
}
