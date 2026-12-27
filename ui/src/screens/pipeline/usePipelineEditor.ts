// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { App as AntApp } from 'antd';
import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type PointerEvent as ReactPointerEvent,
} from 'react';
import {
  createPipeline,
  getPipelineTemplate,
  isFailure,
  listAgents,
  listAlertChannels,
  listAssets,
  listBuildConfigs,
  listMembers,
  listPipelineTemplates,
  listPipelines,
  listScripts,
  simulatePipeline,
  updatePipeline,
  type Agent,
  type AlertChannelView,
  type BuildConfigView,
  type Page,
  type PipelineConcurrency,
  type PipelineDefinitionView,
  type PipelineFailurePolicy,
  type PipelineParameter,
  type PipelineSimulationView,
  type PipelineStageConfig,
  type PipelineStageWrite,
  type PipelineTemplateSummaryView,
  type PipelineTemplateView,
  type PipelineWrite,
  type ScriptView,
} from '../../api/api';
import { useReporter } from '../../components/FailureReporter';
import { useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { t } from '../../i18n/i18n';
import { scrollElementIntoView } from '../../utils/scroll';
import { stageKindOptions } from './StageEditorFields';
import type { References } from './PipelineEditorParts';
import { cloneStagesForInsertion } from './graphModel';
import { useHistoryState } from './useHistoryState';
import { StageConfigError, defaultTimeout, newStage, normalizeConfig } from './stageConfigDefaults';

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
  const initialDraft = {
    name: props.initial?.name ?? '',
    description: props.initial?.description ?? '',
    enabled: props.initial?.enabled ?? true,
    formatVersion: props.initial?.formatVersion ?? 1,
    maxParallelStages: props.initial?.maxParallelStages ?? 8,
    maxParallelInstances: props.initial?.maxParallelInstances ?? 100,
    defaultFailurePolicy: props.initial?.defaultFailurePolicy
      ? props.initial.defaultFailurePolicy
      : ('STOP_PIPELINE' as PipelineFailurePolicy),
    runTimeoutSeconds: props.initial?.runTimeoutSeconds ?? 86400,
    concurrency: props.initial?.concurrency ?? null,
    stages: props.initial?.stages.map((stage) => ({ ...stage, config: { ...stage.config } })) ?? [
      newStage(),
    ],
  };
  const history = useHistoryState(initialDraft);
  const draft = history.value;
  const { name, description, enabled, stages } = draft;
  const formatVersion = draft.formatVersion;
  const [selectedStageKey, setSelectedStageKey] = useState<string | null>(null);
  const [templates, setTemplates] = useState<PipelineTemplateSummaryView[]>([]);
  const [selectedTemplateId, setSelectedTemplateId] = useState<string | null>(null);
  const [simulation, setSimulation] = useState<PipelineSimulationView | null>(null);
  const [simulating, setSimulating] = useState(false);
  const [references, setReferences] = useState<References>({
    builds: [],
    scripts: [],
    agents: [],
    channels: [],
    members: [],
    membersFailed: false,
    pipelines: [],
    assets: [],
  });
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [parametersText, setParametersText] = useState(() =>
    JSON.stringify(props.initial?.parameters ?? [], null, 2),
  );
  const [concurrencyEnabled, setConcurrencyEnabled] = useState(Boolean(props.initial?.concurrency));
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

  useEffect(() => {
    let alive = true;
    void Promise.all([
      listBuildConfigs(1, 200),
      listScripts(1, 200),
      listAgents(1, 200),
      listAlertChannels(1, 200),
    ]).then(([builds, scripts, agents, channels]) => {
      if (!alive || ![builds, scripts, agents, channels].every((answer) => !isFailure(answer))) {
        return;
      }
      setReferences((current) => ({
        ...current,
        builds: (builds as Page<BuildConfigView>).records,
        scripts: (scripts as Page<ScriptView>).records,
        agents: (agents as Page<Agent>).records,
        channels: (channels as Page<AlertChannelView>).records,
      }));
    });
    return () => {
      alive = false;
    };
  }, []);

  useEffect(() => {
    if (!props.graphEditorEnabled) {
      return;
    }
    let alive = true;
    void listPipelineTemplates(1, 200).then((answer) => {
      if (alive && !isFailure(answer) && answer && Array.isArray(answer.records)) {
        setTemplates(answer.records.filter((template) => !template.shared));
      }
    });
    return () => {
      alive = false;
    };
  }, [props.graphEditorEnabled]);

  // The pickers that replaced hand-copied ids - approvers from the member roster, sub-pipelines and
  // secret refs from this tenant's own catalogues. Each read degrades on its own: a refused member list
  // dims only the approver picker instead of emptying every dropdown in the editor.
  useEffect(() => {
    let alive = true;
    void Promise.all([listMembers(1, 200), listPipelines(1, 200), listAssets(1, 200)]).then(
      ([membersAnswer, pipelinesAnswer, assetsAnswer]) => {
        if (!alive) return;
        setReferences((current) => ({
          ...current,
          members: isFailure(membersAnswer) ? [] : membersAnswer.records,
          membersFailed: isFailure(membersAnswer),
          pipelines: isFailure(pipelinesAnswer) ? [] : (pipelinesAnswer.records ?? []),
          assets: isFailure(assetsAnswer) ? [] : (assetsAnswer.records ?? []),
        }));
      },
    );
    return () => {
      alive = false;
    };
  }, []);

  const updateStage = (index: number, patch: Partial<PipelineStageWrite>) => {
    const previous = stages[index];
    const renamed = patch.stageKey && previous && patch.stageKey !== previous.stageKey;
    history.update((current) => ({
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
    history.update((current) => ({
      ...current,
      stages: current.stages.map((row, i) =>
        i === index ? { ...row, config: { ...row.config, ...patch } } : row,
      ),
    }));
  };

  const setStages = useCallback(
    (next: PipelineStageWrite[] | ((rows: PipelineStageWrite[]) => PipelineStageWrite[])) => {
      history.update((current) => ({
        ...current,
        stages: typeof next === 'function' ? next(current.stages) : next,
      }));
    },
    [history.update],
  );

  const patchDraft = (patch: Partial<typeof draft>) => {
    history.update((current) => ({ ...current, ...patch }));
  };

  // The editor is a wide modal; dragging its title bar lets an operator pull it aside to see the list or a
  // run graph behind it. The offset is a plain transform - antd keeps centering the dialog, this shifts it.
  const [offset, setOffset] = useState({ x: 0, y: 0 });
  const dragRef = useRef<{
    startX: number;
    startY: number;
    baseX: number;
    baseY: number;
  } | null>(null);
  const beginDrag = (event: ReactPointerEvent<HTMLDivElement>) => {
    if (event.button !== 0) return;
    event.preventDefault();
    dragRef.current = {
      startX: event.clientX,
      startY: event.clientY,
      baseX: offset.x,
      baseY: offset.y,
    };
    const move = (moveEvent: PointerEvent) => {
      const drag = dragRef.current;
      if (drag === null) return;
      setOffset({
        x: drag.baseX + moveEvent.clientX - drag.startX,
        y: drag.baseY + moveEvent.clientY - drag.startY,
      });
    };
    const end = () => {
      dragRef.current = null;
      window.removeEventListener('pointermove', move);
      window.removeEventListener('pointerup', end);
    };
    window.addEventListener('pointermove', move);
    window.addEventListener('pointerup', end);
  };

  /** Deleting a stage reaches further than its own card: other stages may depend on it. Removing those
   *  references here keeps the saved DAG honest instead of leaving edges pointing at nothing, and the
   *  confirm names what else is affected. */
  const removeStage = (index: number) => {
    const target = stages[index];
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
    message.success(t('pipelines.stageDeleted', { key: target.stageKey }));
  };

  const patchConcurrency = (patch: Partial<PipelineConcurrency>) => {
    patchDraft({
      concurrency: {
        key: draft.concurrency?.key ?? '',
        maxActiveRuns: draft.concurrency?.maxActiveRuns ?? 1,
        maxActiveStages: draft.concurrency?.maxActiveStages ?? null,
        onLimit: draft.concurrency?.onLimit ?? 'QUEUE',
        queueTtlSeconds: draft.concurrency?.queueTtlSeconds ?? 3600,
        priority: draft.concurrency?.priority ?? 5,
        ...patch,
      },
    });
  };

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
      try {
        const parsed = JSON.parse(parametersText);
        if (!Array.isArray(parsed)) throw new Error('not an array');
        const defaults = (parsed as PipelineParameter[])
          .filter((parameter) => parameter.default !== undefined)
          .map((parameter) => [parameter.name, parameter.default] as const);
        parameters = defaults.length === 0 ? undefined : Object.fromEntries(defaults);
      } catch {
        setError(t('pipelines.options.parametersInvalid'));
        return;
      }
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
        try {
          const parsed = JSON.parse(parametersText);
          if (!Array.isArray(parsed)) throw new Error('not an array');
          parameters = parsed as PipelineParameter[];
        } catch {
          setError(t('pipelines.options.parametersInvalid'));
          return;
        }
      }
      const body: PipelineWrite = {
        name,
        description,
        enabled,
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
        stages: stages.map((stage, index) => ({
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
      const message = cause instanceof Error ? cause.message : String(cause);
      setError(message);
      // A config validation error names a stage; the operator lands beside that stage's card with focus
      // in its first field, rather than reading a bare label at the top of a 1440px modal.
      const stageKey = cause instanceof StageConfigError ? cause.stageKey : null;
      if (stageKey !== null) {
        setSelectedStageKey(stageKey);
        requestAnimationFrame(() => {
          const card = document.querySelector<HTMLElement>(
            `[data-stage-editor-key="${CSS.escape(stageKey)}"]`,
          );
          scrollElementIntoView(card, { block: 'center', behavior: 'smooth' });
          card?.querySelector<HTMLElement>('input[aria-label]')?.focus({ preventScroll: true });
        });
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
