// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Card, Collapse, Space, Tag } from 'antd';
import type { PipelineStageDefinitionView } from '../../api/api';
import { t } from '../../i18n/i18n';
import { formatDurationSeconds } from '../../utils/time';
import { failurePolicyKey, runIfKey, stageKindKey } from './i18n/labels';
import { StageConfigSummary } from './StageConfigSummary';

/** Read-only cards for a definition's stages: policy tags, config summary and the raw JSON details. */
export function PipelineStageCards(props: { stages: PipelineStageDefinitionView[] }) {
  const { stages } = props;
  return (
    <>
      {stages.map((stage) => (
        <Card
          key={stage.stageKey}
          size="small"
          title={`${stage.positionIndex + 1}. ${stage.stageKey} · ${t(stageKindKey(stage.kind))}`}
        >
          <Space wrap>
            <Tag>{t(failurePolicyKey(stage.failurePolicy))}</Tag>
            <Tag>{t(runIfKey(stage.runIf))}</Tag>
            <Tag>
              {t('pipelines.timeout')}: {formatDurationSeconds(stage.timeoutSeconds)}
            </Tag>
            {stage.parallelGroup ? <Tag color="blue">{stage.parallelGroup}</Tag> : null}
            {!stage.enabled ? <Tag>{t('pipelines.disabled')}</Tag> : null}
          </Space>
          <StageConfigSummary config={stage.config} />
          <Collapse
            size="small"
            items={[
              {
                key: 'json',
                label: t('pipelines.orchestration.jsonDetails'),
                children: <pre>{JSON.stringify(stage.config, null, 2)}</pre>,
              },
            ]}
          />
        </Card>
      ))}
    </>
  );
}
