// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { PipelineRunStatus, PipelineStageView } from '../../../api/api';

export const ACTIVE_RUN_STATUSES: PipelineRunStatus[] = ['QUEUED', 'RUNNING', 'PAUSED'];
/** Only a stage that did not finish its work can be retried; a success has nothing to redo. */
export const RETRYABLE_STAGE_STATUSES: PipelineStageView['status'][] = [
  'FAILED',
  'ABNORMAL',
  'PARTIAL',
];

export function instanceLabel(stage: PipelineStageView): string {
  try {
    const value = JSON.parse(stage.matrixValuesJson) as {
      matrix?: Record<string, unknown>;
      repeatIndex?: number;
      repeatItem?: unknown;
    };
    const parts = Object.entries(value.matrix ?? {}).map(([key, item]) => {
      const text = typeof item === 'string' ? item : JSON.stringify(item);
      return `${key}=${text}`;
    });
    if (typeof value.repeatIndex === 'number') parts.push(`repeat=${value.repeatIndex}`);
    if (value.repeatItem != null) {
      parts.push(
        `item=${typeof value.repeatItem === 'string' ? value.repeatItem : JSON.stringify(value.repeatItem)}`,
      );
    }
    return `#${stage.instanceIndex}${parts.length ? ` · ${parts.join(' · ')}` : ''}`;
  } catch {
    return `#${stage.instanceIndex}`;
  }
}
