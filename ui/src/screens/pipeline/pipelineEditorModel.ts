// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type {
  PipelineConcurrency,
  PipelineDefinitionView,
  PipelineFailurePolicy,
  PipelineParameter,
  PipelineStageWrite,
  PipelineWrite,
} from '../../api/api';
import { scrollElementIntoView } from '../../utils/scroll';
import { defaultTimeout, newStage, normalizeConfig } from './stageConfigDefaults';

/** The editable draft the history stack holds: identity, limits, concurrency and stages. */
export interface PipelineDraft {
  name: string;
  description: string;
  enabled: boolean;
  formatVersion: number;
  maxParallelStages: number;
  maxParallelInstances: number;
  defaultFailurePolicy: PipelineFailurePolicy;
  runTimeoutSeconds: number;
  concurrency: PipelineConcurrency | null;
  stages: PipelineStageWrite[];
}

/** Builds the editor's opening draft from the stored definition, or a single empty stage for a new pipeline. */
export function initialDraftOf(initial: PipelineDefinitionView | null): PipelineDraft {
  return {
    name: initial?.name ?? '',
    description: initial?.description ?? '',
    enabled: initial?.enabled ?? true,
    formatVersion: initial?.formatVersion ?? 1,
    maxParallelStages: initial?.maxParallelStages ?? 8,
    maxParallelInstances: initial?.maxParallelInstances ?? 100,
    defaultFailurePolicy: initial?.defaultFailurePolicy
      ? initial.defaultFailurePolicy
      : 'STOP_PIPELINE',
    runTimeoutSeconds: initial?.runTimeoutSeconds ?? 86400,
    concurrency: initial?.concurrency ?? null,
    stages: initial?.stages.map((stage) => ({ ...stage, config: { ...stage.config } })) ?? [
      newStage(),
    ],
  };
}

/** Parses the parameter editor text; ok=false means it is not a JSON array. */
export function parseParameters(
  text: string,
): { ok: true; parameters: PipelineParameter[] } | { ok: false } {
  try {
    const parsed = JSON.parse(text);
    if (!Array.isArray(parsed)) {
      return { ok: false };
    }
    return { ok: true, parameters: parsed as PipelineParameter[] };
  } catch {
    return { ok: false };
  }
}

/** The parameter defaults declared by a format-v2 draft, or undefined when none carry a default. */
export function parametersOrDefaults(
  parameters: PipelineParameter[],
): Record<string, unknown> | undefined {
  const defaults = parameters
    .filter((parameter) => parameter.default !== undefined)
    .map((parameter) => [parameter.name, parameter.default] as const);
  return defaults.length === 0 ? undefined : Object.fromEntries(defaults);
}

/** The save request body for the current draft; format-v1 definitions ignore the v2-only options. */
export function pipelineWriteOf(
  draft: PipelineDraft,
  formatVersion: number,
  parameters: PipelineParameter[] | undefined,
  concurrencyEnabled: boolean,
): PipelineWrite {
  return {
    name: draft.name,
    description: draft.description,
    enabled: draft.enabled,
    formatVersion,
    ...(formatVersion === 2
      ? {
          maxParallelStages: draft.maxParallelStages,
          maxParallelInstances: draft.maxParallelInstances,
          defaultFailurePolicy: draft.defaultFailurePolicy,
          runTimeoutSeconds: draft.runTimeoutSeconds,
          ...(parameters === undefined ? {} : { parameters }),
          concurrency: concurrencyEnabled
            ? (draft.concurrency ?? {
                key: '',
                maxActiveRuns: 1,
                maxActiveStages: null,
                onLimit: 'QUEUE',
                queueTtlSeconds: 3600,
                priority: 5,
              })
            : null,
        }
      : {}),
    stages: draft.stages.map((stage, index) => ({
      ...stage,
      positionIndex: index,
      configVersion: stage.configVersion ?? 1,
      config: normalizeConfig(stage),
      timeoutSeconds:
        stage.kind === 'APPROVAL'
          ? (stage.config.approvalTimeoutSeconds ?? 3600)
          : (stage.timeoutSeconds ?? defaultTimeout(stage.kind)),
    })),
  };
}

/**
 * Moves focus beside a stage a validation error named: the operator lands on that stage's card with focus
 * in its first field, rather than reading a bare label at the top of a 1440px modal.
 */
export function focusStageCard(stageKey: string): void {
  requestAnimationFrame(() => {
    const card = document.querySelector<HTMLElement>(
      `[data-stage-editor-key="${CSS.escape(stageKey)}"]`,
    );
    scrollElementIntoView(card, { block: 'center', behavior: 'smooth' });
    card?.querySelector<HTMLElement>('input[aria-label]')?.focus({ preventScroll: true });
  });
}
