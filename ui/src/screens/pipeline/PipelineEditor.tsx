// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { DragOutlined, PlusOutlined, RedoOutlined, UndoOutlined } from '@ant-design/icons';
import { Alert, Button, Input, Modal, Select, Space, Switch, Typography } from 'antd';
import { LocalWriteFailure } from '../../components/LocalWriteFailure';
import { t } from '../../i18n/i18n';
import { PipelineGraphEditor } from './PipelineGraphEditor';
import { PipelineEditorOptions } from './PipelineEditorOptions';
import { StageCard, StageEditorFields } from './StageEditorFields';
import { StageConfigEditor, StageOrchestrationEditor } from './PipelineEditorParts';
import { configForKind, defaultTimeout, newStage } from './stageConfigDefaults';
import { usePipelineEditor, type PipelineEditorProps } from './usePipelineEditor';

export function PipelineEditor(props: PipelineEditorProps) {
  const state = usePipelineEditor(props);
  const {
    writeFailure,
    kindOptions,
    history,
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
    simulating,
    references,
    saving,
    error,
    requestClose,
    updateStage,
    updateConfig,
    setStages,
    patchDraft,
    offset,
    beginDrag,
    removeStage,
    templateOptions,
    loadTemplateStages,
    insertTemplate,
    dryRun,
    save,
    visibleStages,
  } = state;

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
        {error ? <Alert type="error" role="alert" title={error} /> : null}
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
        <PipelineEditorOptions state={state} />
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
        {visibleStages.map(({ stage, index }) => (
          <StageCard
            key={`${stage.stageKey}-${stage.kind}`}
            stage={stage}
            stages={stages}
            index={index}
            onDelete={() => removeStage(index)}
          >
            <StageEditorFields
              stage={stage}
              index={index}
              kindOptions={kindOptions}
              updateStage={updateStage}
              firstRunIfLocked
              onKindChange={(kind) =>
                updateStage(index, {
                  kind,
                  config: configForKind(kind, references),
                  timeoutSeconds: defaultTimeout(kind),
                })
              }
              parallelGroup={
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
              }
            />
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
          </StageCard>
        ))}
        <Button icon={<PlusOutlined />} onClick={() => setStages((rows) => [...rows, newStage()])}>
          {t('pipelines.addStage')}
        </Button>
      </Space>
    </Modal>
  );
}
