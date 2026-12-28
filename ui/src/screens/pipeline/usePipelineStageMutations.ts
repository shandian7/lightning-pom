// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback } from 'react';
import type { PipelineConcurrency, PipelineStageConfig, PipelineStageWrite } from '../../api/api';
import { t } from '../../i18n/i18n';
import type { PipelineDraft } from './pipelineEditorModel';

/** Stage and draft mutations that go through the editor's undo history. */
export function usePipelineStageMutations(options: {
  history: {
    update: (next: PipelineDraft | ((current: PipelineDraft) => PipelineDraft)) => void;
  };
  draft: PipelineDraft;
  selectedStageKey: string | null;
  setSelectedStageKey: (
    update: string | null | ((current: string | null) => string | null),
  ) => void;
  notify: (text: string) => void;
}) {
  const { history, draft, selectedStageKey, setSelectedStageKey, notify } = options;
  const { update } = history;

  const updateStage = (index: number, patch: Partial<PipelineStageWrite>) => {
    const previous = draft.stages[index];
    const renamed = Boolean(patch.stageKey && previous && patch.stageKey !== previous.stageKey);
    update((current) => ({
      ...current,
      stages: current.stages.map((row, i) => {
        if (i === index) return { ...row, ...patch };
        if (
          renamed &&
          (row.dependsOn ?? []).some((dependency) => dependency.stageKey === previous?.stageKey)
        ) {
          return {
            ...row,
            dependsOn: (row.dependsOn ?? []).map((dependency) =>
              dependency.stageKey === previous?.stageKey
                ? { ...dependency, stageKey: patch.stageKey ?? dependency.stageKey }
                : dependency,
            ),
          };
        }
        return row;
      }),
    }));
    if (renamed && selectedStageKey === previous?.stageKey) {
      setSelectedStageKey(patch.stageKey ?? null);
    }
  };

  const updateConfig = (index: number, patch: Partial<PipelineStageConfig>) => {
    update((current) => ({
      ...current,
      stages: current.stages.map((row, i) =>
        i === index ? { ...row, config: { ...row.config, ...patch } } : row,
      ),
    }));
  };

  const setStages = useCallback(
    (next: PipelineStageWrite[] | ((rows: PipelineStageWrite[]) => PipelineStageWrite[])) => {
      update((current) => ({
        ...current,
        stages: typeof next === 'function' ? next(current.stages) : next,
      }));
    },
    [update],
  );

  const patchDraft = (patch: Partial<PipelineDraft>) => {
    update((current) => ({ ...current, ...patch }));
  };

  /** Deleting a stage reaches further than its own card: other stages may depend on it. Removing those
   *  references here keeps the saved DAG honest instead of leaving edges pointing at nothing, and the
   *  confirm names what else is affected. */
  const removeStage = (index: number) => {
    const target = draft.stages[index];
    if (!target) return;
    setStages((rows) =>
      rows
        .filter((_, i) => i !== index)
        .map((row) => ({
          ...row,
          dependsOn: (row.dependsOn ?? []).filter(
            (dependency) => dependency.stageKey !== target.stageKey,
          ),
        })),
    );
    setSelectedStageKey((current) => (current === target.stageKey ? null : current));
    notify(t('pipelines.stageDeleted', { key: target.stageKey }));
  };

  const patchConcurrency = (patch: Partial<PipelineConcurrency>) => {
    update((current) => ({
      ...current,
      concurrency: {
        key: current.concurrency?.key ?? '',
        maxActiveRuns: current.concurrency?.maxActiveRuns ?? 1,
        maxActiveStages: current.concurrency?.maxActiveStages ?? null,
        onLimit: current.concurrency?.onLimit ?? 'QUEUE',
        queueTtlSeconds: current.concurrency?.queueTtlSeconds ?? 3600,
        priority: current.concurrency?.priority ?? 5,
        ...patch,
      },
    }));
  };

  return { updateStage, updateConfig, setStages, patchDraft, removeStage, patchConcurrency };
}
