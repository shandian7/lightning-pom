// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { PipelineStageConfig, PipelineStageKind, PipelineStageWrite } from '../../api/api';
import { t } from '../../i18n/i18n';
import type { References } from './PipelineEditorParts';

/** The default empty stage row for a new pipeline or template. */
export function newStage(): PipelineStageWrite {
  return {
    stageKey: `stage-${crypto.randomUUID().slice(0, 8)}`,
    kind: 'BUILD',
    positionIndex: 0,
    configVersion: 1,
    config: { buildConfigId: null },
    failurePolicy: 'STOP',
    runIf: 'ON_SUCCESS',
    timeoutSeconds: 2100,
    enabled: true,
  };
}

/** The per-kind seed config shared by the pipeline editor and the template stage editor. */
export function configForKind(
  kind: PipelineStageKind,
  references: References,
): PipelineStageConfig {
  if (kind === 'BUILD') return { buildConfigId: references.builds[0]?.id ?? null };
  if (kind === 'SCRIPT')
    return {
      scriptId: references.scripts[0]?.id ?? null,
      agentId: references.agents[0]?.id ?? null,
      variables: {},
      secretRefs: {},
      environment: {},
    };
  if (kind === 'RELEASE') return { upstreamStageKey: null, targets: [] };
  if (kind === 'PIPELINE') return {};
  if (kind === 'APPROVAL') {
    return {
      approverIds: [],
      approvalTimeoutSeconds: 3600,
      approvalTimeoutAction: 'FAIL',
    };
  }
  return {
    channelId: references.channels[0]?.id ?? null,
    templateId: 'PIPELINE_RUN_RESULT',
    variables: {},
  };
}

export function defaultTimeout(kind: PipelineStageKind): number {
  switch (kind) {
    case 'BUILD':
      return 2100;
    case 'SCRIPT':
      return 60;
    case 'RELEASE':
    case 'PIPELINE':
      return 3600;
    case 'NOTIFY':
      return 60;
    case 'APPROVAL':
      return 3600;
  }
}

/** A config validation failure that knows which stage it came from, so the save handler can navigate to it. */
export class StageConfigError extends Error {
  constructor(
    message: string,
    readonly stageKey: string,
  ) {
    super(message);
    this.name = 'StageConfigError';
  }
}

/** Validates the stage config before saving and names the missing field per stage kind. */
export function normalizeConfig(stage: PipelineStageWrite): PipelineStageConfig {
  const config = stage.config;
  // One sentence per missing field, naming the stage: the save error used to be a bare field label at the
  // top of a modal whose stages sit far below the fold.
  const missing = (field: string) =>
    new StageConfigError(
      t('pipelines.fieldRequired', { field, stage: stage.stageKey }),
      stage.stageKey,
    );
  if (stage.kind === 'BUILD' && !config.buildConfigId) throw missing(t('pipelines.buildConfig'));
  if (
    stage.kind === 'SCRIPT' &&
    (!config.scriptId || (!config.agentId && !config.agentIds?.length))
  )
    throw missing(`${t('pipelines.script')} / ${t('pipelines.agent')}`);
  if (
    stage.kind === 'RELEASE' &&
    (!(config.upstreamStageKeys?.length || config.upstreamStageKey) || !config.targets?.length)
  )
    throw missing(`${t('pipelines.upstream')} / ${t('pipelines.targets')}`);
  if (stage.kind === 'NOTIFY' && (!config.channelId || !config.templateId))
    throw missing(`${t('pipelines.channel')} / ${t('pipelines.template')}`);
  if (stage.kind === 'APPROVAL' && (!config.approverIds?.length || !config.approvalTimeoutSeconds))
    throw missing(`${t('pipelines.approverIds')} / ${t('pipelines.approvalTimeout')}`);
  return config;
}
