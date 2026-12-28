// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { App as AntApp } from 'antd';
import { useCallback, useMemo, useState } from 'react';
import {
  createPipeline,
  getPipelineTemplate,
  isFailure,
  simulatePipeline,
  updatePipeline,
  type PipelineDefinitionView,
  type PipelineParameter,
  type PipelineSimulationView,
  type PipelineTemplateView,
} from '../../api/api';
import { useReporter } from '../../components/FailureReporter';
import { useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { t } from '../../i18n/i18n';
import { stageKindOptions } from './StageEditorFields';
import { cloneStagesForInsertion } from './graphModel';
import {
  focusStageCard,
  initialDraftOf,
  parametersOrDefaults,
  parseParameters,
  pipelineWriteOf,
} from './pipelineEditorModel';
import { useEditorDrag } from './useEditorDrag';
import { useHistoryState } from './useHistoryState';
import { usePipelineEditorReferences } from './usePipelineEditorReferences';
import { usePipelineStageMutations } from './usePipelineStageMutations';
import { StageConfigError } from './stageConfigDefaults';

export interface PipelineEditorProps {
  initial: PipelineDefinitionView | null;
  graphEditorEnabled: boolean;
  onCancel: () => void;
  onSaved: () => void;
}

/**
 * State, catalog reads, undo history, save/dry-run and stage mutations for the pipeline editor modal.
 * The view component only composes the layout and delegates every write through the returned handlers.
 */
export function usePipelineEditor(props: PipelineEditorProps) {
  const writeFailure = useLocalWriteFailure(useReporter(), 'pipeline-write');
  const { message } = AntApp.useApp();
  // Rebuilt per render rather than memoized: the language switch re-renders the tree, and a cached array
  // would keep yesterday's labels on screen.
  const kindOptions = stageKindOptions();
  const initialDraft = initialDraftOf(props.initial);
  const history = useHistoryState(initialDraft);
  const draft = history.value;
  const { name, description, enabled, stages } = draft;
  const formatVersion = draft.formatVersion;
  const [selectedStageKey, setSelectedStageKey] = useState<string | null>(null);
  const [selectedTemplateId, setSelectedTemplateId] = useState<string | null>(null);
  const [simulation, setSimulation] = useState<PipelineSimulationView | null>(null);
  const [simulating, setSimulating] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [parametersText, setParametersText] = useState(() =>
    JSON.stringify(props.initial?.parameters ?? [], null, 2),
  );
  const [concurrencyEnabled, setConcurrencyEnabled] = useState(Boolean(props.initial?.concurrency));
  const { templates, references } = usePipelineEditorReferences({
    graphEditorEnabled: props.graphEditorEnabled,
  });
  const { updateStage, updateConfig, setStages, patchDraft, removeStage, patchConcurrency } =
    usePipelineStageMutations({
      history,
      draft,
      selectedStageKey,
      setSelectedStageKey,
      notify: (text) => message.success(text),
    });
  // Undo/redo already protects against stepping back over an accidental edit, but it does not protect
  // the whole draft from the X, mask, Esc or a route change. The dirty set is everything save() reads:
  // the history draft, plus the parameter text and concurrency switch when format v2 makes them part of
  // the write. Re-serializing keeps "back to the stored value" clean instead of treating every touch
  // as permanent work.
  const dirty =
    JSON.stringify(draft) !== JSON.stringify(initialDraft) ||
    (formatVersion === 2 &&
      parametersText !== JSON.stringify(props.initial?.parameters ?? [], null, 2)) ||
    (formatVersion === 2 && concurrencyEnabled !== Boolean(props.initial?.concurrency));
  const requestClose = useDirtyClose(dirty, props.onCancel);

  // The editor is a wide modal; dragging its title bar lets an operator pull it aside to see the list or a
  // run graph behind it.
  const { offset, beginDrag } = useEditorDrag();

  const templateOptions = useMemo(
    () => templates.map((template) => ({ id: template.id, name: template.name })),
    [templates],
  );
  const loadTemplateStages = useCallback(
    async (templateId: string) => {
      const answer = await getPipelineTemplate(templateId);
      if (isFailure(answer)) {
        writeFailure.note(answer);
        return [];
      }
      return (answer as PipelineTemplateView).stages;
    },
    [writeFailure.note],
  );

  const insertTemplate = async () => {
    if (!selectedTemplateId) return;
    const answer = await getPipelineTemplate(selectedTemplateId);
    if (isFailure(answer)) return writeFailure.note(answer);
    const template = answer as PipelineTemplateView;
    const reserved = new Set(stages.map((stage) => stage.stageKey));
    const inserted = cloneStagesForInsertion(template.stages, reserved);
    setStages((rows) => [
      ...rows,
      ...inserted.map((stage, index) => ({ ...stage, positionIndex: rows.length + index })),
    ]);
    setSelectedTemplateId(null);
  };

  const dryRun = async () => {
    if (!props.initial) return;
    // The simulator answers for the saved definition, but the parameter values the draft declares are
    // input to that run, and they used to be dropped: every trial ran with an empty parameter set.
    let parameters: Record<string, unknown> | undefined;
    if (formatVersion === 2 && parametersText.trim().length > 0) {
      const parsed = parseParameters(parametersText);
      if (!parsed.ok) {
        setError(t('pipelines.options.parametersInvalid'));
        return;
      }
      parameters = parametersOrDefaults(parsed.parameters);
    }
    setSimulating(true);
    const answer = await simulatePipeline(
      props.initial.id,
      parameters === undefined ? { dryRun: true } : { dryRun: true, parameters },
    );
    setSimulating(false);
    if (isFailure(answer)) return writeFailure.note(answer);
    writeFailure.note(null);
    setSimulation(answer);
  };

  const save = async () => {
    setError(null);
    try {
      let parameters: PipelineParameter[] | undefined;
      if (formatVersion === 2) {
        const parsed = parseParameters(parametersText);
        if (!parsed.ok) {
          setError(t('pipelines.options.parametersInvalid'));
          return;
        }
        parameters = parsed.parameters;
      }
      const body = pipelineWriteOf(draft, formatVersion, parameters, concurrencyEnabled);
      setSaving(true);
      const answer = props.initial
        ? await updatePipeline(props.initial.id, body)
        : await createPipeline(body);
      setSaving(false);
      if (isFailure(answer)) return writeFailure.note(answer);
      writeFailure.note(null);
      props.onSaved();
    } catch (cause) {
      setSaving(false);
      setError(cause instanceof Error ? cause.message : String(cause));
      // A config validation error names a stage; the operator lands beside that stage's card with focus
      // in its first field, rather than reading a bare label at the top of a 1440px modal.
      if (cause instanceof StageConfigError) {
        setSelectedStageKey(cause.stageKey);
        focusStageCard(cause.stageKey);
      }
    }
  };

  const visibleStages = stages
    .map((stage, index) => ({ stage, index }))
    .filter(({ stage }) => !selectedStageKey || stage.stageKey === selectedStageKey);

  return {
    writeFailure,
    message,
    kindOptions,
    history,
    draft,
    name,
    description,
    enabled,
    stages,
    formatVersion,
    selectedStageKey,
    setSelectedStageKey,
    templates,
    selectedTemplateId,
    setSelectedTemplateId,
    simulation,
    setSimulation,
    simulating,
    references,
    saving,
    error,
    parametersText,
    setParametersText,
    concurrencyEnabled,
    setConcurrencyEnabled,
    requestClose,
    updateStage,
    updateConfig,
    setStages,
    patchDraft,
    offset,
    beginDrag,
    removeStage,
    patchConcurrency,
    templateOptions,
    loadTemplateStages,
    insertTemplate,
    dryRun,
    save,
    visibleStages,
  };
}

export type PipelineEditorState = ReturnType<typeof usePipelineEditor>;
