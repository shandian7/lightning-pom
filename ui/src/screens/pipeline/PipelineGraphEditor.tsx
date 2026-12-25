// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { RedoOutlined, UndoOutlined } from '@ant-design/icons';
import { Button, Select, Space } from 'antd';
import { memo } from 'react';
import type { PipelineStageWrite } from '../../api/api';
import { t } from '../../i18n/i18n';
import { GraphEdgePanel } from './GraphEdgePanel';
import { GraphValidationPanel } from './GraphValidationPanel';
import { PipelineGraphCanvas } from './PipelineGraphCanvas';
import { useGraphEditor } from './useGraphEditor';

export type EditorTemplateOption = {
  id: string;
  name: string;
};

export const PipelineGraphEditor = memo(function PipelineGraphEditor(props: {
  stages: PipelineStageWrite[];
  onChange: (stages: PipelineStageWrite[]) => void;
  onInspect: (stageKey: string | null) => void;
  templates?: EditorTemplateOption[];
  onLoadTemplateStages?: (templateId: string) => Promise<PipelineStageWrite[]>;
  /** The editor's undo/redo, surfaced beside the graph: deleting a node is one keypress away, and the
   *  undo lived in a toolbar above the graph where it was easy to miss. */
  onUndo?: () => void;
  onRedo?: () => void;
  canUndo?: boolean;
  canRedo?: boolean;
}) {
  const editor = useGraphEditor({
    stages: props.stages,
    onChange: props.onChange,
    onInspect: props.onInspect,
    onLoadTemplateStages: props.onLoadTemplateStages,
  });

  return (
    <div className="pipeline-workbench">
      <div className="pipeline-workbench-toolbar">
        <Space wrap>
          <Button onClick={editor.autoLayout}>{t('pipelines.graph.autoLayout')}</Button>
          <Button icon={<UndoOutlined />} disabled={!props.canUndo} onClick={props.onUndo}>
            {t('common.undo')}
          </Button>
          <Button icon={<RedoOutlined />} disabled={!props.canRedo} onClick={props.onRedo}>
            {t('common.redo')}
          </Button>
          <Button disabled={editor.selectedIds.length === 0} onClick={editor.copy}>
            {t('pipelines.graph.copy')}
          </Button>
          <Button disabled={editor.clipboard.length === 0} onClick={editor.paste}>
            {t('pipelines.graph.paste')}
          </Button>
          <Button danger disabled={editor.selectedIds.length === 0} onClick={editor.remove}>
            {t('common.delete')}
          </Button>
          {props.templates?.length ? (
            <>
              <Select
                style={{ minWidth: 180 }}
                placeholder={t('pipelines.graph.templatePlaceholder')}
                value={editor.templateId}
                onChange={(value: string) => editor.setTemplateId(value)}
                options={props.templates.map((template) => ({
                  value: template.id,
                  label: template.name,
                }))}
              />
              <Button
                disabled={!editor.templateId}
                loading={editor.inserting}
                onClick={() => void editor.insertTemplate()}
              >
                {t('pipelines.graph.insertTemplate')}
              </Button>
            </>
          ) : null}
        </Space>
      </div>
      <div className="pipeline-workbench-grid">
        <PipelineGraphCanvas
          nodes={editor.canvasNodes}
          edges={editor.canvasEdges}
          selectedIds={editor.selectedIds}
          onSelect={editor.select}
          selectedEdgeId={editor.selectedEdgeId}
          onEdgeSelect={editor.selectEdge}
          onMove={editor.moveNodes}
          onConnect={editor.connectNodes}
          label={t('pipelines.graph.title')}
        />
        {editor.selectedEdge ? (
          <GraphEdgePanel
            edge={editor.selectedEdge}
            onCondition={editor.changeEdgeCondition}
            onDelete={editor.deleteSelectedEdge}
          />
        ) : null}
        <GraphValidationPanel
          issues={editor.issues}
          onSelectStage={(stageKey) => editor.select([stageKey])}
        />
      </div>
    </div>
  );
});
