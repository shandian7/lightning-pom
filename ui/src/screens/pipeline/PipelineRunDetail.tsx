// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ArrowLeftOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Space } from 'antd';
import { InlineFailures } from '../../components/InlineFailures';
import { t } from '../../i18n/i18n';
import { PipelineChainEvents } from './PipelineChainEvents';
import { PipelineRunGraph } from './PipelineRunGraph';
import { ArtifactsSection } from './run/ArtifactsSection';
import { CrossTenantRunPanel } from './run/CrossTenantRunPanel';
import { ApprovalDecisionModal, ManifestModal } from './run/RunDialogs';
import { RunHeader } from './run/RunHeader';
import { DefinitionSnapshot, RunSummary } from './run/RunSummary';
import { ACTIVE_RUN_STATUSES } from './run/runModel';
import { StageLogModal } from './run/StageLogModal';
import { StagesSection } from './run/StagesSection';
import { usePipelineRunDetail } from './run/usePipelineRunDetail';

export function PipelineRunDetail(props: {
  runId: string;
  definitionId: string;
  onBack: () => void;
}) {
  const {
    readFailures,
    run,
    crossTenantRun,
    stages,
    artifacts,
    loading,
    logStage,
    setLogStage,
    manifest,
    setManifest,
    decision,
    setDecision,
    comment,
    setComment,
    busy,
    retryingStage,
    definitionByKey,
    refresh,
    lastReadAt,
    stale,
    inspectStage,
    cancel,
    rerun,
    retryStage,
    openDecision,
    decide,
    download,
  } = usePipelineRunDetail(props.runId, props.definitionId);

  if (crossTenantRun) {
    return (
      <CrossTenantRunPanel
        run={crossTenantRun}
        loading={loading}
        onRefresh={() => void refresh()}
        onBack={props.onBack}
      />
    );
  }

  if (!run && !loading && readFailures.run !== undefined) {
    return (
      <Card>
        <Space orientation="vertical" size={16} style={{ width: '100%' }}>
          <InlineFailures failures={[readFailures.run]} onRetry={() => void refresh()} />
          <Button icon={<ArrowLeftOutlined aria-hidden="true" />} onClick={props.onBack}>
            {t('pipelines.title')}
          </Button>
        </Space>
      </Card>
    );
  }

  if (!run && !loading) {
    return (
      <Alert
        type="error"
        title={t('permission.denied')}
        action={<Button onClick={props.onBack}>{t('common.close')}</Button>}
      />
    );
  }

  return (
    <Card>
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <InlineFailures
          failures={[readFailures.run, readFailures.stages, readFailures.artifacts]}
          onRetry={() => void refresh()}
        />
        <RunHeader
          run={run}
          runId={props.runId}
          loading={loading}
          busy={busy}
          onBack={props.onBack}
          onRefresh={() => void refresh()}
          onCancel={() => void cancel()}
          onRerun={() => void rerun()}
          lastReadAt={lastReadAt}
          stale={stale}
        />
        {run ? <RunSummary run={run} /> : null}
        {run ? (
          <PipelineRunGraph
            runId={run.id}
            active={ACTIVE_RUN_STATUSES.includes(run.status)}
            snapshot={run.definitionSnapshot}
            run={run}
            onInspectStage={inspectStage}
          />
        ) : null}
        {run ? <PipelineChainEvents runId={run.id} /> : null}
        <StagesSection
          stages={stages}
          definitionByKey={definitionByKey}
          retryingStage={retryingStage}
          onShowLogs={setLogStage}
          onRetry={retryStage}
          onOpenDecision={openDecision}
        />
        <ArtifactsSection artifacts={artifacts} onShowManifest={setManifest} />
        {run ? <DefinitionSnapshot run={run} /> : null}
      </Space>
      {decision ? (
        <ApprovalDecisionModal
          decision={decision}
          comment={comment}
          busy={busy}
          onCommentChange={setComment}
          onConfirm={() => void decide()}
          onCancel={() => setDecision(null)}
        />
      ) : null}
      {logStage ? (
        <StageLogModal
          stage={logStage}
          scriptStage={definitionByKey.get(logStage.stageKey)?.kind === 'SCRIPT'}
          runId={props.runId}
          onClose={() => setLogStage(null)}
        />
      ) : null}
      {manifest ? (
        <ManifestModal
          artifact={manifest}
          runId={props.runId}
          onClose={() => setManifest(null)}
          onDownload={(entry) => void download(manifest, entry)}
        />
      ) : null}
    </Card>
  );
}
