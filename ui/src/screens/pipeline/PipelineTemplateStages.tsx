import { DragOutlined, PlusOutlined } from '@ant-design/icons';
import {
  Alert,
  App as AntApp,
  Button,
  Card,
  Collapse,
  Input,
  Modal,
  Space,
  Typography,
} from 'antd';
import { useRef, useState } from 'react';
import {
  createPipelineTemplate,
  isFailure,
  updatePipelineTemplate,
  type PipelineStageConfig,
  type PipelineStageKind,
  type PipelineStageWrite,
  type PipelineTemplateView,
  type PipelineTemplateWrite,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { useModalDrag } from '../../hooks/useModalDrag';
import { t } from '../../i18n/i18n';
import { StageDeleteButton, StageEditorFields, stageKindOptions } from './StageEditorFields';
import {
  StageConfigEditor,
  StageOrchestrationEditor,
  type References,
} from './PipelineEditorParts';

/** A template stores the same stage shape a definition does; this is the snapshot's readonly view opened
 *  up for editing, with the config copied so an edit never mutates the last saved answer. */
function writableStages(stages: PipelineTemplateView['stages']): PipelineStageWrite[] {
  return stages.map((stage) => ({
    ...stage,
    configVersion: stage.configVersion ?? 1,
    config: { ...stage.config },
  }));
}

function templateDraft(initial: PipelineTemplateView | null) {
  return {
    name: initial?.name ?? '',
    description: initial?.description ?? '',
    stages: initial ? writableStages(initial.stages) : [newStage()],
  };
}

/** The same per-kind defaults the pipeline editor seeds, so switching a template stage's kind does not
 *  leave a shape that only fails on save. */
function emptyConfig(kind: PipelineStageKind, references: References): PipelineStageConfig {
  if (kind === 'BUILD') return { buildConfigId: references.builds[0]?.id };
  if (kind === 'SCRIPT') {
    return {
      scriptId: references.scripts[0]?.id,
      agentId: references.agents[0]?.id,
      variables: {},
      secretRefs: {},
      environment: {},
    };
  }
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

/**
 * The template editor: a structured stage list built from the same editors a pipeline uses, replacing the
 * single JSON textarea that asked an operator to hand-write an array of stage objects. Raw JSON stays one
 * Collapse away for the audit case.
 */
export function PipelineTemplateEditorDialog(props: {
  initial: PipelineTemplateView | null;
  references: References;
  onCancel: () => void;
  onSaved: () => void;
  report: Reporter;
}) {
  const writeFailure = useLocalWriteFailure(props.report, 'pipeline-templates-write');
  const { message } = AntApp.useApp();
  const initialDraft = useRef(templateDraft(props.initial));
  const initialSnapshot = useRef(JSON.stringify(initialDraft.current)).current;
  const [name, setName] = useState(initialDraft.current.name);
  const [description, setDescription] = useState(initialDraft.current.description);
  const [stages, setStages] = useState<PipelineStageWrite[]>(initialDraft.current.stages);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const dirty = JSON.stringify({ name, description, stages }) !== initialSnapshot;
  const requestClose = useDirtyClose(dirty, props.onCancel);
  const { style, handleProps } = useModalDrag();
  const formatVersion = props.initial?.formatVersion ?? 2;

  const kindOptions = stageKindOptions();

  const save = async () => {
    setBusy(true);
    setError(null);
    const body: PipelineTemplateWrite = {
      name,
      description,
      enabled: true,
      formatVersion,
      stages: stages.map((stage, index) => ({
        ...stage,
        positionIndex: index,
        configVersion: stage.configVersion ?? 1,
        config: { ...stage.config },
      })),
    };
    const answer = props.initial
      ? await updatePipelineTemplate(props.initial.id, {
          ...body,
          expectedVersion: props.initial.templateVersion,
        })
      : await createPipelineTemplate(body);
    setBusy(false);
    // A refusal belongs to this open editor: the draft and its stage list stay mounted.
    if (isFailure(answer)) {
      writeFailure.note(answer);
      return;
    }
    writeFailure.note(null);
    props.onSaved();
  };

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
    message.success(t('pipelines.stageDeleted', { key: target.stageKey }));
  };

  const updateStage = (index: number, patch: Partial<PipelineStageWrite>) => {
    const previous = stages[index];
    const renamed = patch.stageKey && previous && patch.stageKey !== previous.stageKey;
    setStages((rows) =>
      rows.map((row, i) => {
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
    );
  };

  const updateConfig = (index: number, patch: Partial<PipelineStageWrite['config']>) => {
    setStages((rows) =>
      rows.map((row, i) => (i === index ? { ...row, config: { ...row.config, ...patch } } : row)),
    );
  };

  return (
    <Modal
      title={
        <div className="pipeline-editor-drag-handle" {...handleProps}>
          <DragOutlined />
          {props.initial ? t('pipelines.edit') : t('pipelines.templates.create')}
        </div>
      }
      open
      width={1200}
      style={style}
      onOk={() => void save()}
      onCancel={requestClose}
      confirmLoading={busy}
    >
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <LocalWriteFailure failure={writeFailure.failure} onClose={writeFailure.clear} />
        {error ? <Alert type="error" title={error} /> : null}
        <Space.Compact block>
          <Space.Addon>{t('common.name')}</Space.Addon>
          <Input
            aria-label={t('common.name')}
            value={name}
            onChange={(event) => setName(event.target.value)}
          />
        </Space.Compact>
        <Typography.Text>{t('pipelines.description')}</Typography.Text>
        <Input.TextArea
          aria-label={t('pipelines.description')}
          value={description}
          onChange={(event) => setDescription(event.target.value)}
        />
        {stages.map((stage, index) => {
          const dependentCount = stages.filter(
            (row) =>
              row.stageKey !== stage.stageKey &&
              (row.dependsOn ?? []).some((dependency) => dependency.stageKey === stage.stageKey),
          ).length;
          return (
            <Card
              key={`${stage.stageKey}-${stage.kind}`}
              data-stage-editor-key={stage.stageKey}
              size="small"
              title={`${index + 1}. ${stage.stageKey || t('pipelines.stageUnnamed')}`}
              extra={
                <StageDeleteButton
                  stage={stage}
                  dependentCount={dependentCount}
                  onDelete={() => removeStage(index)}
                />
              }
            >
              <Space orientation="vertical" size={12} style={{ width: '100%' }}>
                <StageEditorFields
                  stage={{ ...stage, timeoutSeconds: stage.timeoutSeconds ?? 2100 }}
                  index={index}
                  kindOptions={kindOptions}
                  updateStage={updateStage}
                  onKindChange={(kind) =>
                    updateStage(index, {
                      kind,
                      config: emptyConfig(kind, props.references) as PipelineStageConfig,
                    })
                  }
                />
                <StageConfigEditor
                  stage={stage}
                  index={index}
                  stages={stages}
                  references={props.references}
                  updateConfig={updateConfig}
                  updateStage={updateStage}
                />
                {formatVersion === 2 ? (
                  <StageOrchestrationEditor
                    stage={stage}
                    index={index}
                    stages={stages}
                    references={props.references}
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
        <Collapse
          size="small"
          items={[
            {
              key: 'json',
              label: t('pipelines.orchestration.jsonDetails'),
              children: <pre>{JSON.stringify(stages, null, 2)}</pre>,
            },
          ]}
        />
      </Space>
    </Modal>
  );
}
