// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Card, Descriptions, Space } from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  exportPipelineDefinition,
  getPipeline,
  importPipelineDefinition,
  isFailure,
  listPipelineRuns,
  savePipelineAsTemplate,
  startPipeline,
  type Failure,
  type PipelineDefinitionView,
  type PipelineRunSummaryView,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { usePermissions } from '../../permissions/PermissionProvider';
import { PipelineChains } from './PipelineChains';
import { PipelineDefinitionHeader } from './PipelineDefinitionHeader';
import { PipelineEditor } from './PipelineEditor';
import {
  PipelineDefinitionDeniedCard,
  PipelineDefinitionFailureCard,
} from './PipelineDefinitionStates';
import { PipelineDefinitionSaveModal } from './PipelineDefinitionSaveModal';
import { PipelineDefinitionHistoryTable } from './PipelineDefinitionHistoryTable';
import { PipelineRevisionPanel } from './PipelineRevisionPanel';
import { PipelineStageCards } from './PipelineStageCards';
import { PipelineTriggers } from './PipelineTriggers';

export function PipelineDefinitionDetail(props: {
  id: string;
  onBack: () => void;
  onOpen: (id: string) => void;
  onRun: (id: string) => void;
}) {
  const permissions = usePermissions();
  const onReadFailure = useReport('pipeline-detail');
  const onWriteFailure = useReport('pipeline-write');
  const [readFailures, setReadFailures] = useState<{
    definition?: Failure;
    history?: Failure;
  }>({});
  const [definition, setDefinition] = useState<PipelineDefinitionView | null>(null);
  const [history, setHistory] = useState<PipelineRunSummaryView[]>([]);
  const [loading, setLoading] = useState(true);
  const titleRef = useRef<HTMLHeadingElement>(null);
  const title = definition?.name ?? props.id;
  const definitionId = definition?.id ?? null;
  useEffect(() => {
    // A background refresh replaces the definition object; only the first arrival or a route change
    // should move focus to the title, not every poll.
    if (definitionId !== null) titleRef.current?.focus({ preventScroll: true });
  }, [definitionId]);
  const [editor, setEditor] = useState(false);
  const [savingTemplate, setSavingTemplate] = useState(false);
  const [templateName, setTemplateName] = useState('');
  const [busy, setBusy] = useState(false);

  const reload = useCallback(async () => {
    setLoading(true);
    const [definitionAnswer, historyAnswer] = await Promise.all([
      getPipeline(props.id),
      listPipelineRuns(props.id, undefined, 20),
    ]);
    const failures: { definition?: Failure; history?: Failure } = {};
    if (isFailure(definitionAnswer)) {
      failures.definition = definitionAnswer;
    } else {
      setDefinition(definitionAnswer);
    }
    if (isFailure(historyAnswer)) {
      failures.history = historyAnswer;
    } else {
      setHistory(historyAnswer.records);
    }
    setReadFailures(failures);
    onReadFailure(escalatedFailure(Object.values(failures)));
    setLoading(false);
    return Object.keys(failures).length === 0;
  }, [props.id, onReadFailure]);

  const { refresh } = useLiveRefresh(reload);

  const run = async () => {
    setBusy(true);
    const answer = await startPipeline(props.id);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    props.onRun(answer.id);
  };

  const dryRun = async () => {
    setBusy(true);
    const answer = await startPipeline(props.id, undefined, undefined, 5, true);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    props.onRun(answer.id);
  };

  const saveTemplate = async () => {
    setBusy(true);
    const answer = await savePipelineAsTemplate(props.id, templateName, definition?.description);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    setSavingTemplate(false);
    setTemplateName('');
  };

  const importFile = async (file: File | undefined) => {
    if (!file) return;
    setBusy(true);
    const answer = await importPipelineDefinition(file);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    props.onOpen(answer.id);
  };

  const exportDefinition = async (format: 'json' | 'yaml') => {
    setBusy(true);
    const answer = await exportPipelineDefinition(props.id, format);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    const url = URL.createObjectURL(answer.blob);
    const anchor = document.createElement('a');
    anchor.href = url;
    anchor.download = answer.filename;
    anchor.click();
    URL.revokeObjectURL(url);
  };

  if (!definition && !loading && readFailures.definition !== undefined) {
    return (
      <PipelineDefinitionFailureCard
        failure={readFailures.definition}
        onRetry={() => void refresh()}
        onBack={props.onBack}
      />
    );
  }

  if (!definition && !loading) {
    return <PipelineDefinitionDeniedCard onBack={props.onBack} />;
  }

  return (
    <Card>
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <InlineFailures
          failures={[readFailures.definition, readFailures.history]}
          onRetry={() => void refresh()}
        />
        <PipelineDefinitionHeader
          permissions={permissions}
          title={title}
          titleRef={titleRef}
          definitionId={props.id}
          busy={busy}
          onBack={props.onBack}
          onImportFile={(file: File | undefined) => void importFile(file)}
          onExport={(format: 'json' | 'yaml') => void exportDefinition(format)}
          onSaveTemplate={() => {
            setTemplateName(`${definition?.name ?? 'pipeline'}-template`);
            setSavingTemplate(true);
          }}
          onEdit={() => setEditor(true)}
          onRun={() => void run()}
          onDryRun={() => void dryRun()}
        />
        {definition ? (
          <Descriptions
            column={2}
            items={[
              {
                key: 'version',
                label: t('common.version'),
                children: definition.definitionVersion,
              },
              {
                key: 'enabled',
                label: t('pipelines.enabled'),
                children: definition.enabled ? t('pipelines.enabled') : t('pipelines.disabled'),
              },
              {
                key: 'description',
                label: t('pipelines.description'),
                children: definition.description || '—',
              },
            ]}
          />
        ) : null}
        {definition ? (
          <>
            <PipelineTriggers definitionId={definition.id} />
            <PipelineRevisionPanel
              key={definition.definitionVersion}
              definitionId={definition.id}
              definitionVersion={definition.definitionVersion}
              onRestored={() => void refresh()}
            />
          </>
        ) : null}
        {definition ? <PipelineChains definitionId={definition.id} /> : null}
        <PipelineStageCards stages={definition?.stages ?? []} />
        <PipelineDefinitionHistoryTable history={history} loading={loading} onRun={props.onRun} />
      </Space>
      <PipelineDefinitionSaveModal
        open={savingTemplate}
        busy={busy}
        name={templateName}
        onNameChange={setTemplateName}
        onOk={() => void saveTemplate()}
        onCancel={() => setSavingTemplate(false)}
      />
      {editor && definition ? (
        <PipelineEditor
          initial={definition}
          graphEditorEnabled={definition.graphEditorEnabled}
          onCancel={() => setEditor(false)}
          onSaved={() => {
            setEditor(false);
            void refresh();
          }}
        />
      ) : null}
    </Card>
  );
}
