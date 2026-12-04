import { ArrowLeftOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Space } from 'antd';
import { useCallback, useMemo, useState } from 'react';
import {
  approvePipelineStage,
  cancelPipelineRun,
  downloadPipelineArtifact,
  getPipelineRun,
  isCrossTenantRunView,
  isFailure,
  listPipelineArtifacts,
  listPipelineStages,
  rerunPipeline,
  rejectPipelineStage,
  retryPipelineStage,
  type CrossTenantRunView,
  type Failure,
  type PipelineArtifactView,
  type PipelineManifestEntry,
  type PipelineRunView,
  type PipelineStageView,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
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
import { StagesSection, type ApprovalDecision } from './run/StagesSection';

export function PipelineRunDetail(props: {
  runId: string;
  definitionId: string;
  report: Reporter;
  onBack: () => void;
}) {
  const onReadFailure = props.report('pipeline-run');
  const onWriteFailure = props.report('pipeline-write');
  const [readFailures, setReadFailures] = useState<{
    run?: Failure;
    stages?: Failure;
    artifacts?: Failure;
  }>({});
  const [run, setRun] = useState<PipelineRunView | null>(null);
  const [crossTenantRun, setCrossTenantRun] = useState<CrossTenantRunView | null>(null);
  const [stages, setStages] = useState<PipelineStageView[]>([]);
  const [artifacts, setArtifacts] = useState<PipelineArtifactView[]>([]);
  const [loading, setLoading] = useState(true);
  const [logStage, setLogStage] = useState<PipelineStageView | null>(null);
  const [manifest, setManifest] = useState<PipelineArtifactView | null>(null);
  const [decision, setDecision] = useState<ApprovalDecision | null>(null);
  const [comment, setComment] = useState('');
  const [busy, setBusy] = useState(false);
  /** The stage whose retry is in flight; the other retry buttons disable rather than spin. */
  const [retryingStage, setRetryingStage] = useState<string | null>(null);
  const definitionByKey = useMemo(
    () => new Map((run?.definitionSnapshot.stages ?? []).map((stage) => [stage.stageKey, stage])),
    [run?.definitionSnapshot.stages],
  );

  const reload = useCallback(async () => {
    setLoading(true);
    const runAnswer = await getPipelineRun(props.runId);
    if (isFailure(runAnswer)) {
      setReadFailures((current) => ({ ...current, run: runAnswer }));
      onReadFailure(escalatedFailure([runAnswer]));
      setLoading(false);
      return false;
    }
    if (isCrossTenantRunView(runAnswer)) {
      setReadFailures({});
      setCrossTenantRun(runAnswer);
      setRun(null);
      setStages([]);
      setArtifacts([]);
      onReadFailure(null);
      setLoading(false);
      return true;
    }
    setCrossTenantRun(null);
    setRun(runAnswer);
    const [stageAnswer, artifactAnswer] = await Promise.all([
      listPipelineStages(props.runId),
      listPipelineArtifacts(props.runId),
    ]);
    const failures: { stages?: Failure; artifacts?: Failure } = {};
    if (isFailure(stageAnswer)) {
      failures.stages = stageAnswer;
    } else {
      setStages(stageAnswer);
    }
    if (isFailure(artifactAnswer)) {
      failures.artifacts = artifactAnswer;
    } else {
      setArtifacts(artifactAnswer);
    }
    setReadFailures(failures);
    onReadFailure(escalatedFailure(Object.values(failures)));
    setLoading(false);
    return Object.keys(failures).length === 0;
  }, [props.runId, onReadFailure]);

  const currentStatus = run?.status ?? crossTenantRun?.status;
  const { refresh, lastReadAt, stale } = useLiveRefresh(reload, {
    active: currentStatus != null && ACTIVE_RUN_STATUSES.includes(currentStatus),
    subject: props.runId,
  });

  const inspectStage = (stageKey: string) => {
    const stage = stages.find((row) => row.stageKey === stageKey && row.rowRole === 'AGGREGATE');
    if (stage) setLogStage(stage);
  };

  const cancel = async () => {
    setBusy(true);
    const answer = await cancelPipelineRun(props.runId);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    void refresh();
  };

  const rerun = async () => {
    setBusy(true);
    const answer = await rerunPipeline(props.runId);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    window.location.hash = `#/pipelines/runs/${props.definitionId}/${answer.id}`;
  };

  const retryStage = useCallback(
    async (stage: PipelineStageView) => {
      // The spinner belongs to the stage being retried: a shared flag used to spin every retry button
      // on the screen at once, which said "all of these are running" about one click.
      setRetryingStage(stage.stageRunId);
      const answer = await retryPipelineStage(
        props.runId,
        stage.stageRunId,
        stage.parentStageRunId ? stage.instanceKey : undefined,
        stage.targetKey || undefined,
      );
      setRetryingStage(null);
      if (isFailure(answer)) return onWriteFailure(answer);
      onWriteFailure(null);
      void refresh();
    },
    [props.runId, refresh, onWriteFailure],
  );

  const openDecision = useCallback((next: ApprovalDecision) => {
    setComment('');
    setDecision(next);
  }, []);

  const decide = async () => {
    if (!decision) return;
    setBusy(true);
    const answer = decision.approve
      ? await approvePipelineStage(props.runId, decision.stage.stageRunId, comment)
      : await rejectPipelineStage(props.runId, decision.stage.stageRunId, comment);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    setDecision(null);
    setComment('');
    void refresh();
  };

  const download = async (artifact: PipelineArtifactView, entry: PipelineManifestEntry) => {
    const answer = await downloadPipelineArtifact(props.runId, artifact.id, entry.name);
    if (isFailure(answer)) return onWriteFailure(answer);
    const url = URL.createObjectURL(answer.blob);
    const anchor = document.createElement('a');
    anchor.href = url;
    anchor.download = answer.filename;
    anchor.click();
    URL.revokeObjectURL(url);
  };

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
            report={props.report}
            onInspectStage={inspectStage}
          />
        ) : null}
        {run ? <PipelineChainEvents runId={run.id} report={props.report} /> : null}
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
          report={props.report}
        />
      ) : null}
      {manifest ? (
        <ManifestModal
          artifact={manifest}
          runId={props.runId}
          onClose={() => setManifest(null)}
          onDownload={(entry) => void download(manifest, entry)}
          report={props.report}
        />
      ) : null}
    </Card>
  );
}
