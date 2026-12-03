import { DragOutlined, PlusOutlined, RedoOutlined, UndoOutlined } from '@ant-design/icons';
import {
  Alert,
  App as AntApp,
  Button,
  Card,
  Descriptions,
  Input,
  InputNumber,
  Modal,
  Popconfirm,
  Select,
  Space,
  Switch,
  Tag,
  Typography,
} from 'antd';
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
  type PipelineRunIf,
  type PipelineSimulationView,
  type PipelineStageConfig,
  type PipelineStageKind,
  type PipelineStageWrite,
  type PipelineTemplateSummaryView,
  type PipelineTemplateView,
  type PipelineWrite,
  type ScriptView,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { t } from '../../i18n/i18n';
import { formatDurationSeconds } from '../../utils/time';
import { PipelineGraphEditor } from './PipelineGraphEditor';
import { failurePolicyKey, onLimitKey, runIfKey, stageKindKey } from './i18n/labels';
import {
  StageConfigEditor,
  StageOrchestrationEditor,
  type References,
} from './PipelineEditorParts';
import { cloneStagesForInsertion } from './graphModel';
import { useHistoryState } from './useHistoryState';

export function PipelineEditor(props: {
  initial: PipelineDefinitionView | null;
  graphEditorEnabled: boolean;
  onCancel: () => void;
  onSaved: () => void;
  report: Reporter;
}) {
  const writeFailure = useLocalWriteFailure(props.report, 'pipeline-write');
  const { message } = AntApp.useApp();
  // Rebuilt per render rather than memoized: the language switch re-renders the tree, and a cached array
  // would keep yesterday's labels on screen.
  const kindOptions = [
    { value: 'BUILD', label: t(stageKindKey('BUILD')) },
    { value: 'SCRIPT', label: t(stageKindKey('SCRIPT')) },
    { value: 'RELEASE', label: t(stageKindKey('RELEASE')) },
    { value: 'NOTIFY', label: t(stageKindKey('NOTIFY')) },
    { value: 'APPROVAL', label: t(stageKindKey('APPROVAL')) },
    { value: 'PIPELINE', label: t(stageKindKey('PIPELINE')) },
  ];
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
              parameters,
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
              : stage.timeoutSeconds,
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
      setError(cause instanceof Error ? cause.message : String(cause));
    }
  };

  const visibleStages = stages
    .map((stage, index) => ({ stage, index }))
    .filter(({ stage }) => !selectedStageKey || stage.stageKey === selectedStageKey);

  return (
    <Modal
      title={
        <div className="pipeline-editor-drag-handle" onPointerDown={beginDrag}>
          <DragOutlined />
          {props.initial ? t('pipelines.edit') : t('pipelines.create')}
        </div>
      }
      open
      width={1440}
      style={{
        transform:
          offset.x === 0 && offset.y === 0 ? undefined : `translate(${offset.x}px, ${offset.y}px)`,
      }}
      onCancel={requestClose}
      onOk={() => void save()}
      confirmLoading={saving}
    >
      <LocalWriteFailure failure={writeFailure.failure} onClose={writeFailure.clear} />
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        {error ? <Alert type="error" title={error} /> : null}
        <Space wrap>
          <Button icon={<UndoOutlined />} disabled={!history.canUndo} onClick={history.undo}>
            {t('common.undo')}
          </Button>
          <Button icon={<RedoOutlined />} disabled={!history.canRedo} onClick={history.redo}>
            {t('common.redo')}
          </Button>
          <Select
            aria-label={t('pipelines.templates.title')}
            placeholder={t('pipelines.templates.title')}
            value={selectedTemplateId}
            onChange={setSelectedTemplateId}
            options={templates.map((template) => ({ value: template.id, label: template.name }))}
            style={{ minWidth: 240 }}
          />
          <Button disabled={!selectedTemplateId} onClick={() => void insertTemplate()}>
            {t('pipelines.templates.instantiate')}
          </Button>
          <Space>
            {t('pipelines.orchestration.v2')}
            <Switch
              checked={formatVersion === 2}
              onChange={(value) => patchDraft({ formatVersion: value ? 2 : 1 })}
            />
          </Space>
          <Button disabled={!props.initial} loading={simulating} onClick={() => void dryRun()}>
            {t('pipelines.orchestration.dryRun')}
          </Button>
          <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
            {t('pipelines.orchestration.dryRunSavedOnly')}
          </Typography.Text>
        </Space>
        {simulation ? (
          <Card
            size="small"
            title={
              <>
                <Tag color="blue">{t('pipelines.orchestration.dryRunBadge')}</Tag>
                {t('pipelines.orchestration.simulation')}
              </>
            }
            extra={
              <Button size="small" onClick={() => setSimulation(null)}>
                {t('common.close')}
              </Button>
            }
          >
            <Space orientation="vertical" size={8} style={{ width: '100%' }}>
              <Space wrap>
                <Tag>
                  {t('pipelines.orchestration.matrixInstances')}: {simulation.matrixInstances}
                </Tag>
                <Tag>
                  {t('pipelines.orchestration.loopInstances')}: {simulation.loopInstances}
                </Tag>
                <Tag>
                  {t('pipelines.orchestration.concurrencyPeak')}:{' '}
                  {simulation.expectedConcurrencyPeak}
                </Tag>
              </Space>
              <Descriptions
                column={1}
                size="small"
                items={[
                  {
                    key: 'order',
                    label: t('pipelines.orchestration.topologicalOrder'),
                    children: simulation.topologicalOrder.join(' → ') || '—',
                  },
                  {
                    key: 'critical',
                    label: t('pipelines.graph.criticalPath'),
                    children: simulation.criticalPath.join(' → ') || '—',
                  },
                  {
                    key: 'conditions',
                    label: t('pipelines.orchestration.conditionResults'),
                    children:
                      Object.entries(simulation.conditionResults)
                        .map(([key, value]) => `${key}=${value}`)
                        .join(', ') || '—',
                  },
                  {
                    key: 'joins',
                    label: t('pipelines.orchestration.joinResults'),
                    children:
                      Object.entries(simulation.joinResults)
                        .map(([key, value]) => `${key}=${value}`)
                        .join(', ') || '—',
                  },
                ]}
              />
              {simulation.warnings.length ? (
                <Alert type="warning" showIcon title={simulation.warnings.join('; ')} />
              ) : null}
              {simulation.errors.length ? (
                <Alert type="error" showIcon title={simulation.errors.join('; ')} />
              ) : null}
            </Space>
          </Card>
        ) : null}
        {formatVersion === 2 ? (
          <Card size="small" title={t('pipelines.options.title')}>
            <Space orientation="vertical" size={12} style={{ width: '100%' }}>
              <Space wrap size={24}>
                <label htmlFor="pipeline-max-stages">
                  {t('pipelines.options.maxParallelStages')}
                  <InputNumber
                    id="pipeline-max-stages"
                    min={1}
                    max={64}
                    value={draft.maxParallelStages}
                    onChange={(value) => patchDraft({ maxParallelStages: value ?? 1 })}
                  />
                </label>
                <label htmlFor="pipeline-max-instances">
                  {t('pipelines.options.maxParallelInstances')}
                  <InputNumber
                    id="pipeline-max-instances"
                    min={1}
                    max={1000}
                    value={draft.maxParallelInstances}
                    onChange={(value) => patchDraft({ maxParallelInstances: value ?? 1 })}
                  />
                </label>
                <label htmlFor="pipeline-failure-policy">
                  {t('pipelines.options.defaultFailurePolicy')}
                  <Select
                    id="pipeline-failure-policy"
                    value={draft.defaultFailurePolicy}
                    onChange={(value) => patchDraft({ defaultFailurePolicy: value })}
                    options={[
                      { value: 'STOP_PIPELINE', label: t(failurePolicyKey('STOP_PIPELINE')) },
                      { value: 'STOP_BRANCH', label: t(failurePolicyKey('STOP_BRANCH')) },
                      { value: 'CONTINUE', label: t(failurePolicyKey('CONTINUE')) },
                    ]}
                    style={{ minWidth: 180 }}
                  />
                </label>
                <label htmlFor="pipeline-run-timeout">
                  {t('pipelines.options.runTimeoutSeconds')}
                  <InputNumber
                    id="pipeline-run-timeout"
                    min={1}
                    max={86400}
                    value={draft.runTimeoutSeconds}
                    onChange={(value) => patchDraft({ runTimeoutSeconds: value ?? 86400 })}
                  />
                </label>
              </Space>
              <Space wrap size={24} align="center">
                <Space>
                  <Switch checked={concurrencyEnabled} onChange={setConcurrencyEnabled} />
                  {t('pipelines.options.concurrency')}
                </Space>
                {concurrencyEnabled ? (
                  <>
                    <label htmlFor="pipeline-concurrency-key">
                      {t('pipelines.options.concurrencyKey')}
                      <Input
                        id="pipeline-concurrency-key"
                        value={draft.concurrency?.key ?? ''}
                        placeholder={t('pipelines.options.concurrencyKeyHint')}
                        onChange={(event) => patchConcurrency({ key: event.target.value })}
                      />
                    </label>
                    <label htmlFor="pipeline-concurrency-runs">
                      {t('pipelines.options.maxActiveRuns')}
                      <InputNumber
                        id="pipeline-concurrency-runs"
                        min={1}
                        max={100}
                        value={draft.concurrency?.maxActiveRuns ?? 1}
                        onChange={(value) => patchConcurrency({ maxActiveRuns: value ?? 1 })}
                      />
                    </label>
                    <label htmlFor="pipeline-concurrency-limit">
                      {t('pipelines.options.onLimit')}
                      <Select
                        id="pipeline-concurrency-limit"
                        value={draft.concurrency?.onLimit ?? 'QUEUE'}
                        onChange={(value) => patchConcurrency({ onLimit: value })}
                        options={[
                          { value: 'QUEUE', label: t(onLimitKey('QUEUE')) },
                          { value: 'SKIP', label: t(onLimitKey('SKIP')) },
                          { value: 'FAIL', label: t(onLimitKey('FAIL')) },
                        ]}
                        style={{ minWidth: 140 }}
                      />
                    </label>
                    <label htmlFor="pipeline-concurrency-ttl">
                      {t('pipelines.options.queueTtlSeconds')}
                      <InputNumber
                        id="pipeline-concurrency-ttl"
                        min={60}
                        max={86400}
                        value={draft.concurrency?.queueTtlSeconds ?? 3600}
                        onChange={(value) => patchConcurrency({ queueTtlSeconds: value ?? 3600 })}
                      />
                    </label>
                    <label htmlFor="pipeline-concurrency-priority">
                      {t('pipelines.options.priority')}
                      <InputNumber
                        id="pipeline-concurrency-priority"
                        min={0}
                        max={9}
                        value={draft.concurrency?.priority ?? 5}
                        onChange={(value) => patchConcurrency({ priority: value ?? 5 })}
                      />
                    </label>
                  </>
                ) : null}
              </Space>
              <label htmlFor="pipeline-parameters">
                {t('pipelines.options.parameters')}
                <Input.TextArea
                  id="pipeline-parameters"
                  value={parametersText}
                  onChange={(event) => setParametersText(event.target.value)}
                  autoSize={{ minRows: 4, maxRows: 12 }}
                  spellCheck={false}
                />
              </label>
            </Space>
          </Card>
        ) : null}
        <Space.Compact block>
          <Space.Addon>{t('common.name')}</Space.Addon>
          <Input
            aria-label={t('common.name')}
            value={name}
            onChange={(event) => patchDraft({ name: event.target.value })}
          />
        </Space.Compact>
        <Typography.Text>{t('pipelines.description')}</Typography.Text>
        <Input.TextArea
          aria-label={t('pipelines.description')}
          value={description}
          onChange={(event) => patchDraft({ description: event.target.value })}
        />
        <Space>
          {t('pipelines.enabled')}
          <Switch checked={enabled} onChange={(value) => patchDraft({ enabled: value })} />
        </Space>
        {props.graphEditorEnabled ? (
          <PipelineGraphEditor
            stages={stages}
            onChange={setStages}
            onInspect={setSelectedStageKey}
            templates={templateOptions}
            onLoadTemplateStages={loadTemplateStages}
            onUndo={history.undo}
            onRedo={history.redo}
            canUndo={history.canUndo}
            canRedo={history.canRedo}
          />
        ) : null}
        {selectedStageKey ? (
          <Button onClick={() => setSelectedStageKey(null)}>{t('pipelines.stages')}</Button>
        ) : null}
        {visibleStages.map(({ stage, index }) => {
          const dependentCount = stages.filter(
            (row) =>
              row.stageKey !== stage.stageKey &&
              (row.dependsOn ?? []).some((dependency) => dependency.stageKey === stage.stageKey),
          ).length;
          return (
            <Card
              key={`${stage.stageKey}-${stage.kind}`}
              size="small"
              title={`${index + 1}. ${stage.stageKey || t('pipelines.stageUnnamed')}`}
              extra={
                <Popconfirm
                  title={t('pipelines.stageDeleteTitle', { key: stage.stageKey })}
                  description={
                    dependentCount > 0
                      ? t('pipelines.stageDeleteBody', { count: dependentCount })
                      : t('pipelines.stageDeleteClean')
                  }
                  okText={t('common.delete')}
                  cancelText={t('common.cancel')}
                  okButtonProps={{ danger: true }}
                  onConfirm={() => removeStage(index)}
                >
                  <Button danger>{t('common.delete')}</Button>
                </Popconfirm>
              }
            >
              <Space orientation="vertical" size={12} style={{ width: '100%' }}>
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
                    options={kindOptions}
                    style={{ minWidth: 150 }}
                    popupMatchSelectWidth={false}
                    onChange={(kind) =>
                      updateStage(index, {
                        kind: kind as PipelineStageKind,
                        config: configForKind(kind as PipelineStageKind, references),
                        timeoutSeconds: defaultTimeout(kind as PipelineStageKind),
                      })
                    }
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
                    value={index === 0 ? 'ON_SUCCESS' : (stage.runIf ?? 'ON_SUCCESS')}
                    style={{ minWidth: 160 }}
                    popupMatchSelectWidth={false}
                    options={[
                      { value: 'ON_SUCCESS', label: t(runIfKey('ON_SUCCESS')) },
                      { value: 'ON_FAILURE', label: t(runIfKey('ON_FAILURE')) },
                      { value: 'ALWAYS', label: t(runIfKey('ALWAYS')) },
                    ]}
                    disabled={index === 0}
                    onChange={(runIf) => updateStage(index, { runIf: runIf as PipelineRunIf })}
                  />
                  <Space.Compact>
                    <Space.Addon>{t('pipelines.timeout')}</Space.Addon>
                    <Input
                      aria-label={t('pipelines.timeout')}
                      type="number"
                      value={stage.timeoutSeconds}
                      onChange={(event) =>
                        updateStage(index, { timeoutSeconds: Number(event.target.value) })
                      }
                    />
                  </Space.Compact>
                  <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
                    {t('pipelines.approxDuration', {
                      duration: formatDurationSeconds(stage.timeoutSeconds ?? 0),
                    })}
                  </Typography.Text>
                  <Space.Compact>
                    <Space.Addon>{t('pipelines.parallelGroup')}</Space.Addon>
                    <Input
                      aria-label={t('pipelines.parallelGroup')}
                      value={stage.parallelGroup ?? ''}
                      placeholder={t('pipelines.parallelGroup')}
                      onChange={(event) =>
                        updateStage(index, {
                          parallelGroup: event.target.value.trim() || null,
                        })
                      }
                    />
                  </Space.Compact>
                  <Switch
                    aria-label={t('pipelines.enabled')}
                    checked={stage.enabled}
                    onChange={(value) => updateStage(index, { enabled: value })}
                  />
                </Space>
                <StageConfigEditor
                  stage={stage}
                  index={index}
                  stages={stages}
                  references={references}
                  updateConfig={updateConfig}
                  updateStage={updateStage}
                />
                {formatVersion === 2 ? (
                  <StageOrchestrationEditor
                    stage={stage}
                    index={index}
                    stages={stages}
                    references={references}
                    updateStage={updateStage}
                  />
                ) : null}
              </Space>
            </Card>
          );
        })}
        <Button icon={<PlusOutlined />} onClick={() => setStages((rows) => [...rows, newStage()])}>
          {t('pipelines.addStage')}
        </Button>
      </Space>
    </Modal>
  );
}

function newStage(): PipelineStageWrite {
  return {
    stageKey: `stage-${crypto.randomUUID().slice(0, 8)}`,
    kind: 'BUILD',
    positionIndex: 0,
    configVersion: 1,
    config: { buildConfigId: undefined },
    failurePolicy: 'STOP',
    runIf: 'ON_SUCCESS',
    timeoutSeconds: 2100,
    enabled: true,
  };
}

function configForKind(kind: PipelineStageKind, references: References): PipelineStageConfig {
  if (kind === 'BUILD') return { buildConfigId: references.builds[0]?.id };
  if (kind === 'SCRIPT')
    return {
      scriptId: references.scripts[0]?.id,
      agentId: references.agents[0]?.id,
      variables: {},
      secretRefs: {},
      environment: {},
    };
  if (kind === 'RELEASE') return { upstreamStageKey: undefined, targets: [] };
  if (kind === 'PIPELINE') return {};
  if (kind === 'APPROVAL') {
    return {
      approverIds: [],
      approvalTimeoutSeconds: 3600,
      approvalTimeoutAction: 'FAIL',
    };
  }
  return {
    channelId: references.channels[0]?.id,
    templateId: 'PIPELINE_RUN_RESULT',
    variables: {},
  };
}

function defaultTimeout(kind: PipelineStageKind): number {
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

function normalizeConfig(stage: PipelineStageWrite): PipelineStageConfig {
  const config = stage.config;
  if (stage.kind === 'BUILD' && !config.buildConfigId) throw new Error(t('pipelines.buildConfig'));
  if (
    stage.kind === 'SCRIPT' &&
    (!config.scriptId || (!config.agentId && !config.agentIds?.length))
  )
    throw new Error(`${t('pipelines.script')} / ${t('pipelines.agent')}`);
  if (
    stage.kind === 'RELEASE' &&
    (!(config.upstreamStageKeys?.length || config.upstreamStageKey) || !config.targets?.length)
  )
    throw new Error(`${t('pipelines.upstream')} / ${t('pipelines.targets')}`);
  if (stage.kind === 'NOTIFY' && (!config.channelId || !config.templateId))
    throw new Error(`${t('pipelines.channel')} / ${t('pipelines.template')}`);
  if (stage.kind === 'APPROVAL' && (!config.approverIds?.length || !config.approvalTimeoutSeconds))
    throw new Error(`${t('pipelines.approverIds')} / ${t('pipelines.approvalTimeout')}`);
  return config;
}
