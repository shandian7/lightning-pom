// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Card, Input, Popconfirm, Select, Space, Switch, Typography } from 'antd';
import type { ReactNode } from 'react';
import type {
  PipelineFailurePolicy,
  PipelineRunIf,
  PipelineStageKind,
  PipelineStageWrite,
} from '../../api/api';
import { t } from '../../i18n/i18n';
import { formatDurationSeconds } from '../../utils/time';
import { failurePolicyKey, runIfKey, stageKindKey } from './i18n/labels';

/**
 * The stage identity/common-policy fields shared by definition and template editing. The two hosts
 * intentionally differ in their kind-change defaults and in the first stage's runIf/parallel-group
 * rules; those differences are props rather than a hidden branch on "template mode".
 */
export function StageEditorFields(props: {
  stage: PipelineStageWrite;
  index: number;
  kindOptions: Array<{ value: string; label: string }>;
  updateStage: (index: number, patch: Partial<PipelineStageWrite>) => void;
  onKindChange: (kind: PipelineStageKind) => void;
  firstRunIfLocked?: boolean;
  parallelGroup?: ReactNode;
}) {
  const { stage, index, updateStage } = props;
  return (
    <Space wrap>
      <Space.Compact>
        <Space.Addon>{t('pipelines.stageKey')}</Space.Addon>
        <Input
          aria-label={t('pipelines.stageKey')}
          value={stage.stageKey}
          onChange={(event) => updateStage(index, { stageKey: event.target.value })}
        />
      </Space.Compact>
      <Select
        aria-label={t('pipelines.kind')}
        value={stage.kind}
        options={props.kindOptions}
        style={{ minWidth: 150 }}
        popupMatchSelectWidth={false}
        onChange={(kind) => props.onKindChange(kind as PipelineStageKind)}
      />
      <Select
        aria-label={t('pipelines.failurePolicy')}
        value={stage.failurePolicy ?? 'STOP'}
        style={{ minWidth: 180 }}
        popupMatchSelectWidth={false}
        options={[
          { value: 'STOP', label: t(failurePolicyKey('STOP')) },
          { value: 'CONTINUE', label: t(failurePolicyKey('CONTINUE')) },
        ]}
        onChange={(failurePolicy) =>
          updateStage(index, { failurePolicy: failurePolicy as PipelineFailurePolicy })
        }
      />
      <Select
        aria-label={t('pipelines.runIf')}
        value={
          props.firstRunIfLocked === true && index === 0
            ? 'ON_SUCCESS'
            : (stage.runIf ?? 'ON_SUCCESS')
        }
        style={{ minWidth: 160 }}
        popupMatchSelectWidth={false}
        options={[
          { value: 'ON_SUCCESS', label: t(runIfKey('ON_SUCCESS')) },
          { value: 'ON_FAILURE', label: t(runIfKey('ON_FAILURE')) },
          { value: 'ALWAYS', label: t(runIfKey('ALWAYS')) },
        ]}
        disabled={props.firstRunIfLocked === true && index === 0}
        onChange={(runIf) => updateStage(index, { runIf: runIf as PipelineRunIf })}
      />
      <Space.Compact>
        <Space.Addon>{t('pipelines.timeout')}</Space.Addon>
        <Input
          aria-label={t('pipelines.timeout')}
          type="number"
          value={stage.timeoutSeconds}
          onChange={(event) => updateStage(index, { timeoutSeconds: Number(event.target.value) })}
        />
      </Space.Compact>
      <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
        {t('pipelines.approxDuration', {
          duration: formatDurationSeconds(stage.timeoutSeconds ?? 0),
        })}
      </Typography.Text>
      {props.parallelGroup}
      <Switch
        aria-label={t('pipelines.enabled')}
        {...(stage.enabled === undefined ? {} : { checked: stage.enabled })}
        onChange={(value) => updateStage(index, { enabled: value })}
      />
    </Space>
  );
}

export function StageCard(props: {
  stage: PipelineStageWrite;
  stages: PipelineStageWrite[];
  index: number;
  onDelete: () => void;
  children: ReactNode;
}) {
  const { stage, stages, index } = props;
  const dependentCount = stages.filter(
    (row) =>
      row.stageKey !== stage.stageKey &&
      (row.dependsOn ?? []).some((dependency) => dependency.stageKey === stage.stageKey),
  ).length;
  return (
    <Card
      data-stage-editor-key={stage.stageKey}
      size="small"
      title={`${index + 1}. ${stage.stageKey || t('pipelines.stageUnnamed')}`}
      extra={
        <StageDeleteButton
          stage={stage}
          dependentCount={dependentCount}
          onDelete={props.onDelete}
        />
      }
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        {props.children}
      </Space>
    </Card>
  );
}

export function StageDeleteButton(props: {
  stage: PipelineStageWrite;
  dependentCount: number;
  onDelete: () => void;
}) {
  return (
    <Popconfirm
      title={t('pipelines.stageDeleteTitle', { key: props.stage.stageKey })}
      description={
        props.dependentCount > 0
          ? t('pipelines.stageDeleteBody', { count: props.dependentCount })
          : t('pipelines.stageDeleteClean')
      }
      okText={t('common.delete')}
      cancelText={t('common.cancel')}
      okButtonProps={{ danger: true }}
      onConfirm={props.onDelete}
    >
      <Button danger>{t('common.delete')}</Button>
    </Popconfirm>
  );
}

export function stageKindOptions(): Array<{ value: string; label: string }> {
  return (['BUILD', 'SCRIPT', 'RELEASE', 'NOTIFY', 'APPROVAL', 'PIPELINE'] as const).map(
    (kind) => ({ value: kind, label: t(stageKindKey(kind)) }),
  );
}
