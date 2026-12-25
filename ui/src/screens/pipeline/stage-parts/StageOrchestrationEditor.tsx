// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Space, Typography } from 'antd';
import type { PipelineStageWrite } from '../../../api/api';
import { t } from '../../../i18n/i18n';
import { DependencyRetrySections } from './DependencyRetrySections';
import { MatrixRepeatSections } from './MatrixRepeatSections';
import { SubPipelineOutputSections } from './SubPipelineOutputSections';
import type { References } from './types';

export function StageOrchestrationEditor(props: {
  stage: PipelineStageWrite;
  index: number;
  stages: PipelineStageWrite[];
  references: References;
  updateStage: (index: number, patch: Partial<PipelineStageWrite>) => void;
}) {
  const { stage, index, stages, references, updateStage } = props;
  const patch = (value: Partial<PipelineStageWrite>) => updateStage(index, value);
  return (
    <Space orientation="vertical" size={8} style={{ width: '100%' }}>
      <Typography.Text strong>{t('pipelines.orchestration.title')}</Typography.Text>
      {DependencyRetrySections({ stage, index, stages, patch })}
      {MatrixRepeatSections({ stage, patch })}
      {SubPipelineOutputSections({ stage, references, patch })}
    </Space>
  );
}
